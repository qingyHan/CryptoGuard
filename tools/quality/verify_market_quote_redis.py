"""使用独立 Redis 7 验证生产报价 Lua，不连接项目数据库或数据卷。"""

import concurrent.futures
import json
import re
import subprocess
import time
import unittest
import uuid
from pathlib import Path


SCRIPTS = (
    Path(__file__).resolve().parents[2] / "crypto-collector/src/main/resources/lua"
)


class QuoteProjectionTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        name = f"cg-quote-test-{uuid.uuid4().hex[:12]}"
        cls.container = subprocess.check_output(
            [
                "docker",
                "run",
                "--detach",
                "--rm",
                "--name",
                name,
                "--label",
                "cryptoguard.purpose=disposable-quote-verification",
                "--network",
                "none",
                "--read-only",
                "--user",
                "redis",
                "--cap-drop",
                "ALL",
                "--security-opt",
                "no-new-privileges",
                "--tmpfs",
                "/data:rw,size=32m",
                "--tmpfs",
                "/tmp:rw,size=8m,mode=1777",
                "--entrypoint",
                "redis-server",
                "redis:7-alpine",
                "--port",
                "0",
                "--unixsocket",
                "/tmp/quote-test.sock",
                "--save",
                "",
                "--appendonly",
                "no",
            ],
            text=True,
            timeout=180,
        ).strip()
        if re.fullmatch(r"[0-9a-f]{64}", cls.container) is None:
            raise RuntimeError("Docker did not return a container ID")
        cls.addClassCleanup(cls.remove_container)
        started = time.monotonic()
        while True:
            try:
                if cls.redis("PING") == "PONG":
                    break
            except subprocess.CalledProcessError:
                pass
            if time.monotonic() - started >= 15:
                raise RuntimeError("Isolated Redis did not become ready")
            time.sleep(0.1)
        version = next(
            line
            for line in cls.redis("INFO", "server").splitlines()
            if line.startswith("redis_version:")
        )
        print(version, flush=True)

    @classmethod
    def remove_container(cls):
        subprocess.run(
            ["docker", "rm", "--force", cls.container],
            check=True,
            capture_output=True,
            timeout=30,
        )

    @classmethod
    def redis(cls, *args):
        return subprocess.check_output(
            [
                "docker",
                "exec",
                cls.container,
                "redis-cli",
                "--raw",
                "-e",
                "-s",
                "/tmp/quote-test.sock",
                *map(str, args),
            ],
            text=True,
            stderr=subprocess.PIPE,
            timeout=30,
        ).strip()

    def test_source_ordering_deadline_and_atomic_projections(self):
        script = (SCRIPTS / "update-source-quote.lua").read_text(encoding="utf-8")
        keys = [
            "source:state",
            "source:price",
            "source:dq",
            "heartbeat:symbol",
            "heartbeat:source",
        ]

        def write(event_time, price, eligible=True, deadline=None):
            deadline = event_time + 60_000 if deadline is None else deadline
            payload = json.dumps(
                {"eventTime": event_time, "validUntil": deadline, "price": price}
            )
            return self.redis(
                "EVAL",
                script,
                len(keys),
                *keys,
                "1" if eligible else "0",
                event_time,
                deadline,
                payload,
                price,
                "0.95",
                "300000",
            )

        now = int(time.time() * 1000)
        self.assertEqual("1", write(now, "100"))
        original_deadline = self.redis("PEXPIRETIME", keys[0])
        self.assertEqual("0", write(now - 1000, "90"))
        self.assertEqual("2", write(now - 200_000, "80", False))
        self.assertEqual("100", self.redis("GET", keys[1]))
        self.assertGreaterEqual(int(self.redis("GET", keys[3])), now)
        self.assertEqual(original_deadline, self.redis("PEXPIRETIME", keys[0]))
        self.assertEqual("3", write(now, "80", True, now - 1))
        self.assertEqual("100", self.redis("GET", keys[1]))
        # 同毫秒按 Redis 执行顺序更新，不延长绝对有效期。
        self.assertEqual("1", write(now, "101"))
        self.assertEqual("101", self.redis("GET", keys[1]))
        self.assertEqual(original_deadline, self.redis("PEXPIRETIME", keys[0]))
        with concurrent.futures.ThreadPoolExecutor(max_workers=8) as pool:
            list(
                pool.map(lambda step: write(now + step, str(1000 + step)), range(1, 41))
            )
        state = json.loads(self.redis("GET", keys[0]))
        self.assertEqual(now + 40, state["eventTime"])
        self.assertEqual("1040", self.redis("GET", keys[1]))
        self.assertEqual("0.95", self.redis("GET", keys[2]))
        self.assertEqual(1, len({self.redis("PEXPIRETIME", key) for key in keys[:3]}))

    def test_fused_withdrawal_recovery_and_atomic_projections(self):
        script = (SCRIPTS / "update-fused-quote.lua").read_text(encoding="utf-8")
        keys = ["fused:state", "fused:price"]

        def fuse(generation, available=True, deadline=None):
            deadline = (
                int(time.time() * 1000) + 60_000 if deadline is None else deadline
            )
            payload = {
                "generatedAt": generation,
                "availability": "AVAILABLE" if available else "UNAVAILABLE",
            }
            price = str(100 + generation) if available else ""
            if available:
                payload.update({"fusedPrice": price, "validUntil": deadline})
            return self.redis(
                "EVAL",
                script,
                len(keys),
                *keys,
                generation,
                "1" if available else "0",
                deadline,
                json.dumps(payload),
                price,
                "130000",
            )

        self.assertEqual("1", fuse(1))
        self.assertEqual("2", fuse(2, False))
        self.assertEqual("0", self.redis("EXISTS", keys[1]))
        self.assertEqual(
            "UNAVAILABLE", json.loads(self.redis("GET", keys[0]))["availability"]
        )
        self.assertEqual("0", fuse(1))
        self.assertEqual("1", fuse(3))
        self.assertEqual("0", fuse(2, False))
        self.assertEqual("0", fuse(4, True, int(time.time() * 1000) - 1))
        self.assertEqual("103", self.redis("GET", keys[1]))
        with concurrent.futures.ThreadPoolExecutor(max_workers=8) as pool:
            list(pool.map(fuse, range(5, 36)))
        state = json.loads(self.redis("GET", keys[0]))
        self.assertEqual(35, state["generatedAt"])
        self.assertEqual("135", state["fusedPrice"])
        self.assertEqual(state["fusedPrice"], self.redis("GET", keys[1]))
        self.assertEqual(
            self.redis("PEXPIRETIME", keys[0]), self.redis("PEXPIRETIME", keys[1])
        )


if __name__ == "__main__":
    unittest.main(verbosity=2)
