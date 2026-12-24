#!/usr/bin/env python3
"""Offline volume backup, and restore into a newly allocated Compose project."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import uuid

COMPOSE = Path(__file__).resolve().with_name("compose.yml")
STORES = {"mysql": "/var/lib/mysql", "redis": "/data", "rabbitmq": "/var/lib/rabbitmq"}
HELPER = "redis:7.4.12"


def output(*args):
    return subprocess.check_output(args, text=True).strip()


def check(condition, message):
    if not condition:
        raise SystemExit(message)


def containers(project):
    ids = output("docker", "ps", "-aq", "--filter",
                 f"label=com.docker.compose.project={project}").split()
    return json.loads(output("docker", "inspect", *ids)) if ids else []


def volumes(project, restoring=False):
    result = {}
    for container in containers(project):
        labels = container["Config"]["Labels"]
        check(labels["com.docker.compose.project.config_files"] == str(COMPOSE),
              "Project does not belong to this production compose.yml")
        state = container["State"]
        service = labels["com.docker.compose.service"]
        check(not state["Running"] and not state["Restarting"], f"Stop {service} first")
        if service not in STORES:
            continue
        expected_state = "created" if restoring else "exited"
        check(state["Status"] == expected_state and state["ExitCode"] == 0 and
              not state["OOMKilled"], f"Unexpected shutdown or target state for {service}")
        mounts = [m for m in container["Mounts"] if m["Destination"] == STORES[service]]
        check(len(mounts) == 1 and mounts[0]["Type"] == "volume", f"Wrong mount for {service}")
        volume = mounts[0]["Name"]
        check(volume == f"{project}_{service}-data" and service not in result,
              f"Unexpected volume for {service}")
        check(not output("docker", "ps", "-q", "--filter", f"volume={volume}"),
              f"Volume in use: {volume}")
        # With a multi-platform image store, Image can name the shared index.
        descriptor = container.get("ImageManifestDescriptor") or {}
        result[service] = (volume, descriptor.get("digest") or container["Image"])
    check(set(result) == set(STORES), "Expected exactly three persistent services")
    return result


def digest(path):
    with path.open("rb") as src:
        h = hashlib.sha256()
        for chunk in iter(lambda: src.read(1024 * 1024), b""):
            h.update(chunk)
        return h.hexdigest()


def archive_command(volume, restore=False):
    return ["docker", "run", "--rm", "-i", "--network", "none", "--user", "0",
            "--entrypoint", "sh", "--mount",
            f"type=volume,source={volume},target=/store,volume-nocopy" + ("" if restore else ",readonly"),
            HELPER, "-ec", "cd /store; " + (
                'test -z "$(ls -A)"; exec tar -xzpf -' if restore else
                'test -n "$(ls -A)"; exec tar -czpf - .')]


def backup(project, folder):
    sources = volumes(project)
    folder.mkdir(mode=0o700)  # Never overwrite a previous backup.
    manifest = {}
    for service, (volume, image) in sources.items():
        path = folder / f"{service}.tar.gz"
        with path.open("xb") as dest:
            subprocess.run(archive_command(volume), stdout=dest, check=True)
        manifest[service] = {"image": image, "sha256": digest(path)}
    check(volumes(project) == sources, "Backup source changed")
    (folder / "manifest.json").write_text(json.dumps(manifest, indent=2))


def restore(folder, env_file):
    manifest = json.loads((folder / "manifest.json").read_text())
    check(set(manifest) == set(STORES), "Incomplete backup manifest")
    for service in STORES:
        path = folder / f"{service}.tar.gz"
        check(path.is_file() and digest(path) == manifest[service]["sha256"],
              f"Invalid backup for {service}")

    project = "fairdrop-restore-" + uuid.uuid4().hex
    check(not containers(project) and not output("docker", "volume", "ls", "-q",
          "--filter", f"name={project}_"), "Restore project already exists")
    compose = ["docker", "compose"] if not shutil.which("docker-compose") else ["docker-compose"]
    print(project, flush=True)  # Also identifies partial targets when create or extraction fails.
    print(f"Restore project: {project}", file=sys.stderr)
    subprocess.run([*compose, "--env-file", str(env_file), "-f", str(COMPOSE), "-p", project,
                    "create", "--no-build", *STORES], check=True)
    targets = volumes(project, restoring=True)
    for service, (_, image) in targets.items():
        check(image == manifest[service]["image"], f"Use original platform and image for {service}")
    for service in STORES:
        with (folder / f"{service}.tar.gz").open("rb") as src:
            subprocess.run(archive_command(targets[service][0], restore=True), stdin=src, check=True)


if __name__ == "__main__":
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    save = commands.add_parser("backup")
    save.add_argument("project")
    save.add_argument("folder", type=Path)
    load = commands.add_parser("restore")
    load.add_argument("folder", type=Path)
    load.add_argument("--env-file", required=True, type=Path)
    args = parser.parse_args()
    if args.command == "backup":
        backup(args.project, args.folder)
    else:
        restore(args.folder, args.env_file.resolve(strict=True))
