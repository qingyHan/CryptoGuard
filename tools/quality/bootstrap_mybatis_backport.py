"""Build and install the pinned MyBatis backport in a Maven local repository."""
from argparse import ArgumentParser
from concurrent.futures import ThreadPoolExecutor
from hashlib import file_digest, sha256
import json
import os
from pathlib import Path, PurePosixPath
import re
import shutil
import stat
import subprocess
from tempfile import NamedTemporaryFile, mkdtemp
from urllib.request import urlopen
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[2]
LOCK = Path(__file__).with_name("mybatis-backport.lock.json")
CENTRAL = "https://repo.maven.apache.org/maven2/"
UPSTREAM = "https://github.com/mybatis/mybatis-3.git"
MAVEN = "3.10.2"
MAVEN_FILE = f"apache-maven-{MAVEN}-bin.zip"
MAVEN_SHA256 = "7d69999d218e025cf1c14691ba748a09706e47999bd505009403cef9d757c2df"
VERSION = "3.5.20-cryptoguard.6d23f0d3.1"
COORDINATE = PurePosixPath("org/mybatis/mybatis") / VERSION
PARENT_POM = "org/mybatis/mybatis-parent/53/mybatis-parent-53.pom"
REPOSITORY_ID = "canonical-central"
MAVEN_LOCAL_REPOSITORY = "org.apache.maven.plugins:maven-help-plugin:3.5.1:evaluate"


def digest(path):
    with path.open("rb") as data:
        return file_digest(data, "sha256").hexdigest()


def atomic_bytes(destination, content):
    destination.parent.mkdir(parents=True, exist_ok=True)
    with NamedTemporaryFile(dir=destination.parent, delete=False) as output:
        temporary = Path(output.name)
    try:
        temporary.write_bytes(content)
        temporary.replace(destination)
    finally:
        temporary.unlink(missing_ok=True)


def download(target, url, expected):
    if target.is_file():
        if digest(target) != expected:
            raise ValueError(f"Cached artifact hash mismatch: {target.name}")
        return
    target.parent.mkdir(parents=True, exist_ok=True)
    with NamedTemporaryFile(dir=target.parent, delete=False) as output:
        partial = Path(output.name)
    try:
        with partial.open("wb") as output:
            with urlopen(url, timeout=75) as response:
                if not response.url.startswith("https://"):
                    raise ValueError("Artifact download redirected away from HTTPS")
                shutil.copyfileobj(response, output)
        if digest(partial) != expected:
            raise ValueError(f"Downloaded artifact hash mismatch: {target.name}")
        partial.replace(target)
    finally:
        partial.unlink(missing_ok=True)


def prepare_dependencies(manifest, cache, repository):
    def prepare(item):
        coordinate, expected = item
        relative = PurePosixPath(coordinate)
        if (not re.fullmatch(r"[a-zA-Z0-9_.+/-]+", coordinate) or relative.is_absolute()
                or ".." in relative.parts or relative.suffix not in (".jar", ".pom", ".xml")):
            raise ValueError(f"Invalid locked artifact path {coordinate}")
        cached = cache / relative
        download(cached, CENTRAL + coordinate, expected)
        local = repository / relative
        local.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(cached, local)
        if digest(local) != expected:
            raise ValueError(f"Local artifact hash mismatch: {coordinate}")
        return local

    markers = {}
    with ThreadPoolExecutor(max_workers=4) as executor:
        for local in executor.map(prepare, manifest.items()):
            markers.setdefault(local.parent, []).append(local.name)
    for directory, names in markers.items():
        (directory / "_remote.repositories").write_text(
            "".join(f"{name}>{REPOSITORY_ID}=\n" for name in names), encoding="ascii"
        )


def build(work, cache, java, source, locked):
    allowed = ("PATH", "SYSTEMROOT", "WINDIR", "COMSPEC", "TEMP", "TMP", "PATHEXT")
    environment = {key: os.environ[key] for key in allowed if key in os.environ}
    environment.update(GIT_TERMINAL_PROMPT="0", GIT_CONFIG_NOSYSTEM="1",
                       GIT_CONFIG_GLOBAL=os.devnull, TZ="UTC", LC_ALL="C",
                       JAVA_HOME=str(java.parent.parent))
    project = work / "src"
    git = ["git", "-c", "credential.helper=", "-c", "core.autocrlf=false", "-C", str(project)]
    subprocess.run(["git", "init", "-q", str(project)], env=environment, timeout=30, check=True)
    location = str(source) if source else UPSTREAM
    subprocess.run([*git, "fetch", "-q", "--depth=1", location, locked["sourceCommit"]],
                   env=environment, timeout=120, check=True)
    subprocess.run([*git, "checkout", "-q", "--detach", locked["sourceCommit"]],
                   env=environment, timeout=60, check=True)
    archive = subprocess.check_output([*git, "archive", "--format=tar", "HEAD"], env=environment, timeout=30)
    if sha256(archive).hexdigest() != locked["sourceTarSha256"]:
        raise ValueError("MyBatis source archive hash mismatch")
    pom = project / "pom.xml"
    old = b"<version>3.5.20-SNAPSHOT</version>"
    contents = subprocess.check_output([*git, "show", "HEAD:pom.xml"], env=environment, timeout=15)
    if b"\r" in contents or contents.count(old) != 1:
        raise ValueError("Unexpected upstream Maven descriptor")
    pom.write_bytes(contents.replace(old, f"<version>{VERSION}</version>".encode("ascii")))
    if digest(pom) != locked["pomSha256"]:
        raise ValueError("Backport POM does not match the qualified artifact")
    tool = cache / MAVEN_FILE
    download(tool, CENTRAL + f"org/apache/maven/apache-maven/{MAVEN}/{MAVEN_FILE}", MAVEN_SHA256)
    with ZipFile(tool) as archive_zip:
        archive_zip.extractall(work)
    maven = work / f"apache-maven-{MAVEN}"
    launcher, = (maven / "boot").glob("plexus-classworlds-*.jar")
    isolated = work / "repo"
    prepare_dependencies(locked["centralArtifacts"], cache / "maven-cache", isolated)
    settings = work / "settings.xml"
    settings.write_text(
        '<settings xmlns="http://maven.apache.org/SETTINGS/1.2.0">'
        '<mirrors><mirror><id>canonical-central</id><mirrorOf>*</mirrorOf>'
        '<url>https://repo.maven.apache.org/maven2/</url></mirror></mirrors></settings>\n',
        encoding="ascii",
    )
    subprocess.run([
        str(java), "-Xms64m", "-Xmx600m", "-XX:ActiveProcessorCount=2",
        f"-Dmaven.home={maven}", f"-Dclassworlds.conf={maven / 'bin/m2.conf'}",
        f"-Dmaven.multiModuleProjectDirectory={project}", "-classpath", str(launcher),
        "org.codehaus.plexus.classworlds.launcher.Launcher", "-B", "-o", "-ntp",
        "-s", str(settings), "-gs", str(settings), f"-Dmaven.repo.local={isolated}",
        "-P=-format", "-Dlicense.skip=true", "-Dwhitespace.skip=true", "-DskipTests", "package",
    ], cwd=project, env=environment, timeout=900, check=True)
    jar = project / "target" / f"mybatis-{VERSION}.jar"
    if digest(jar) != locked["jarSha256"] or digest(pom) != locked["pomSha256"]:
        raise ValueError("The rebuilt JAR or POM differs from the qualified backport")
    return jar, pom


def installed(repository, locked):
    jar = repository / COORDINATE / f"mybatis-{VERSION}.jar"
    pom = jar.with_suffix(".pom")
    if jar.exists() and digest(jar) != locked["jarSha256"]:
        raise ValueError(f"Existing local JAR conflicts with the qualified backport: {jar}")
    if pom.exists() and digest(pom) != locked["pomSha256"]:
        raise ValueError(f"Existing local POM conflicts with the qualified backport: {pom}")
    return jar, pom, jar.is_file() and pom.is_file()


def maven_local_repository():
    maven = shutil.which("mvn")
    if not maven:
        raise ValueError("Maven is required to resolve the local repository")
    result = subprocess.run([
        maven, "-N", "-B", "-ntp", "-q", "-Dstyle.color=never", MAVEN_LOCAL_REPOSITORY,
        "-Dexpression=session.localRepository.basedir", "-DforceStdout",
    ], cwd=ROOT, capture_output=True, text=True, timeout=120)
    value = re.sub(r"\x1b\[[0-9;]*m", "", result.stdout).strip()
    if result.returncode or not value or "\n" in value or not Path(value).is_absolute():
        raise ValueError("Could not resolve Maven's local repository; check Maven or pass --local-repository")
    return Path(value).resolve()


def remove_worktree(work, parent):
    target = work.resolve(strict=True)
    if target != work or target.parent != parent or not target.name.startswith("mb-"):
        raise ValueError(f"Unexpected backport build directory: {target}")
    if os.name != "nt":
        shutil.rmtree(target)
        return
    # Git pack files are read-only, and Maven can expand paths beyond MAX_PATH.
    def retry_read_only(remove, path, error):
        if not isinstance(error, PermissionError):
            raise error
        attributes = os.lstat(path).st_file_attributes
        if attributes & stat.FILE_ATTRIBUTE_REPARSE_POINT:
            raise error
        os.chmod(path, stat.S_IWRITE)
        remove(path)

    path = str(target)
    native_path = "\\\\?\\UNC\\" + path[2:] if path.startswith("\\\\") else "\\\\?\\" + path
    shutil.rmtree(native_path, onexc=retry_read_only)


def main():
    parser = ArgumentParser(description=__doc__)
    parser.add_argument("--local-repository", type=Path)
    parser.add_argument("--cache", type=Path, default=ROOT / "target" / "mybatis-backport-cache")
    parser.add_argument("--source-checkout", type=Path, help="Optional mirror of the pinned Git commit")
    parser.add_argument("--java-home", type=Path)
    args = parser.parse_args()
    locked = json.loads(LOCK.read_bytes())
    if locked["coordinate"] != "org.mybatis:mybatis:" + VERSION:
        raise ValueError("Backport coordinates differ from build input lock")
    repository = args.local_repository.resolve() if args.local_repository else maven_local_repository()
    installed_jar, installed_pom, ready = installed(repository, locked)
    cache = args.cache.resolve()
    parent = repository / PARENT_POM
    expected_parent = locked["centralArtifacts"][PARENT_POM]
    if parent.is_file():
        if digest(parent) != expected_parent:
            raise ValueError("Existing local MyBatis parent POM hash mismatch")
    else:
        cached_parent = cache / "maven-cache" / PARENT_POM
        download(cached_parent, CENTRAL + PARENT_POM, expected_parent)
        atomic_bytes(parent, cached_parent.read_bytes())
    if ready:
        print(f"Verified local MyBatis backport {VERSION}")
        return
    java_home = args.java_home or os.environ.get("JAVA_HOME")
    executable = "java.exe" if os.name == "nt" else "java"
    java = str(Path(java_home) / "bin" / executable) if java_home else shutil.which(executable)
    if not java or not Path(java).is_file():
        parser.error("Set JAVA_HOME to a JDK 21 installation")
    java = Path(java).resolve()
    cache.mkdir(parents=True, exist_ok=True)
    work = Path(mkdtemp(prefix="mb-", dir=cache.parent))
    try:
        java_project_jar, project_pom = build(work, cache, java, args.source_checkout, locked)
        jar_bytes = java_project_jar.read_bytes()
        pom_bytes = project_pom.read_bytes()
    finally:
        remove_worktree(work, cache.parent)
    installed(repository, locked)
    atomic_bytes(installed_pom, pom_bytes)
    atomic_bytes(installed_jar, jar_bytes)
    _, _, ready = installed(repository, locked)
    if not ready:
        raise ValueError("Installed MyBatis backport files could not be verified")
    print(f"Installed verified MyBatis backport {VERSION}")


if __name__ == "__main__":
    main()
