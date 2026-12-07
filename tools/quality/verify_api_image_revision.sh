#!/usr/bin/env bash
set -euo pipefail

if [[ $# -ne 2 || ! $1 =~ ^[0-9a-f]{40}$ ]]; then
  printf '用法: bash %s <40 位源码提交 SHA> <本地 API 镜像引用>\n' "$0" >&2
  exit 1
fi
expected_revision=$1
image_id=$(docker image inspect --format '{{.Id}}' "$2")
image_revision=$(docker image inspect --format '{{index .Config.Labels "org.opencontainers.image.revision"}}' "$image_id")
if [[ $image_revision != "$expected_revision" ]]; then
  printf 'API 镜像 OCI 修订号与目标源码提交不一致。\n' >&2
  exit 1
fi

work_dir=$(mktemp -d)
build_info=META-INF/build-info.properties
container_id=''
cleanup() {
  local failed=0
  rm -f -- "$work_dir/app.jar" "$work_dir/$build_info" || failed=1
  if [[ -d $work_dir/META-INF ]]; then
    rmdir -- "$work_dir/META-INF" || failed=1
  fi
  rmdir -- "$work_dir" || failed=1
  if [[ -n $container_id ]]; then
    docker rm -v "$container_id" >/dev/null || failed=1
  fi
  if (( failed )); then
    printf 'API 镜像修订校验清理失败。\n' >&2
    exit 1
  fi
}
trap cleanup EXIT

container_id=$(docker create --pull=never --network none "$image_id")
docker cp "$container_id:/app/app.jar" "$work_dir/app.jar"
(cd "$work_dir" && jar --extract --file app.jar "$build_info")
if [[ ! -f $work_dir/$build_info ]] || ! awk -v expected="build.revision=$expected_revision" '
  /^build\.revision=/ {
    sub(/\r$/, "")
    revisions++
    matches += ($0 == expected)
  }
  END { exit !(revisions == 1 && matches == 1) }
' "$work_dir/$build_info"; then
  printf 'API 镜像内 JAR 的构建修订号缺失或与目标源码提交不一致。\n' >&2
  exit 1
fi

trap - EXIT
cleanup
printf 'API 镜像 %s 的 OCI 标签与 JAR 构建修订号一致：%s\n' "$image_id" "$expected_revision"
