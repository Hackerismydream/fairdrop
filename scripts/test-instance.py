#!/usr/bin/env python3
"""Run a host command against five fresh, unpublished Compose services."""
import contextlib
import json
import os
import re
from pathlib import Path
import secrets
import signal
import socket
import socketserver
import subprocess
import sys
import tempfile
import threading
import time

ROOT = Path(__file__).resolve().parents[1]
SERVICES = ("mysql", "redis-master", "redis-replica", "rabbitmq", "toxiproxy")
# OpenSSH owns each loopback listener and uses the fresh project network as its only route.
ROUTES = {
    "mysql": ("mysql", 3306), "redis": ("toxiproxy", 26379),
    "redisDirect": ("redis-master", 6379), "rabbit": ("toxiproxy", 26381),
    "management": ("rabbitmq", 15672), "proxy": ("toxiproxy", 8474),
}


def output(*args):
    return subprocess.check_output(args, text=True).strip()


def tunnel(stack, work, container, listeners):
    """One SSH stream over docker exec carries every role without publishing a Docker port."""
    key = work / "client"
    subprocess.run(["ssh-keygen", "-q", "-t", "ed25519", "-N", "", "-f", key], check=True)
    hostkey = subprocess.check_output(["docker", "exec", "-i", container, "sh", "-ec",
        "umask 077; cat >/run/client.pub; ssh-keygen -q -t ed25519 -N '' -f /run/host; cat /run/host.pub"],
        input=key.with_suffix(".pub").read_bytes(), text=False).decode().strip()
    known = work / "known_hosts"
    known.write_text("fairdrop-test-tunnel " + hostkey + "\n")
    server = ["/usr/sbin/sshd", "-i", "-e", "-f", "/dev/null", "-h", "/run/host",
              "-oAuthorizedKeysFile=/run/client.pub", "-oPermitRootLogin=prohibit-password",
              "-oPasswordAuthentication=no", "-oKbdInteractiveAuthentication=no",
              "-oLogLevel=ERROR", "-oAllowTcpForwarding=local", "-oAllowAgentForwarding=no", "-oX11Forwarding=no"]
    cmd = ["ssh", "-F", "/dev/null", "-MNT", "-S", str(work / "ssh.sock"), "-i", str(key),
           "-oBatchMode=yes", "-oIdentitiesOnly=yes", "-oIdentityAgent=none", "-oExitOnForwardFailure=yes",
           "-oStrictHostKeyChecking=yes", "-oUserKnownHostsFile=" + str(known),
           "-oProxyCommand=docker exec -i " + container + " " + " ".join(server)]
    for role, listener in listeners.items():
        service, port = ROUTES[role]
        cmd.extend(["-L", f"127.0.0.1:{listener.getsockname()[1]}:{service}:{port}"])
        listener.close()
    # SSH must acquire every reserved port before a test can obtain its evidence.
    proc = subprocess.Popen([*cmd, "root@fairdrop-test-tunnel"])

    def stop():
        proc.terminate()
        proc.wait(timeout=15)

    stack.callback(stop)
    for _ in range(120):
        if proc.poll() is not None:
            raise RuntimeError("private test tunnel failed to start")
        if (work / "ssh.sock").exists():
            check = subprocess.run(["ssh", "-F", "/dev/null", "-S", str(work / "ssh.sock"),
                                    "-O", "check", "root@fairdrop-test-tunnel"], capture_output=True)
            if check.returncode == 0:
                return proc
        time.sleep(.1)
    raise RuntimeError("private test tunnel readiness timed out")


class Proof(socketserver.StreamRequestHandler):
    def handle(self):
        if self.server.tunnel.poll() is None:
            self.wfile.write(self.server.evidence)


def serve(stack, server):
    stack.enter_context(server)
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    stack.callback(server.shutdown)


def inspect_instance(project, ids):
    if not re.fullmatch(r"fairdrop-test-[0-9a-f]{24}", project) or set(ids) != {*SERVICES, "tunnel"}:
        raise RuntimeError("unexpected disposable project")
    if not all(re.fullmatch(r"[0-9a-f]{64}", i) for i in ids.values()):
        raise RuntimeError("invalid container identity")
    inspections = json.loads(output("docker", "inspect", *ids.values()))
    if len(inspections) != len(ids):
        raise RuntimeError("incomplete disposable container evidence")
    for name, info in zip(ids, inspections):
        labels = info["Config"]["Labels"]
        if (not info["State"]["Running"] or info["Id"] != ids[name] or labels.get("com.docker.compose.project") != project
                or labels.get("com.docker.compose.service") != name
                or set(info["NetworkSettings"]["Networks"]) != {project + "_default"}
                or any((info["NetworkSettings"]["Ports"] or {}).values())):
            raise RuntimeError("unexpected container identity, network or published port")
    return inspections


def cs_routes():
    """Validate every route before a customer-service test can create its database."""
    ticket = os.environ.get("FAIRDROP_TEST_INSTANCE")
    if not ticket:
        raise RuntimeError("missing live instance; use scripts/test-instance.py")
    with socket.socket(socket.AF_UNIX) as proof:
        proof.settimeout(5)
        proof.connect(ticket)
        with proof.makefile() as stream:
            lease = json.load(stream)
    ids, ports = lease["containers"], lease["ports"]
    inspected = inspect_instance(lease["project"], ids)
    labels = next(c["Config"]["Labels"] for c in inspected if c["Id"] == ids["mysql"])
    if (labels.get("org.fairdrop.test.ticket") != ticket
            or json.loads(labels["org.fairdrop.test.ports"]) != ports or set(ports) != set(ROUTES)):
        raise RuntimeError("routes do not belong to this instance")
    for role, port in ports.items():
        if type(port) != int or not 0 < port <= 65535 or os.environ.get(
                "FAIRDROP_TEST_" + role.upper() + "_PORT") != str(port):
            raise RuntimeError("test route does not match the live instance: " + role)
    host = os.environ.get("FAIRDROP_CS_DB_HOST", "127.0.0.1")
    port = os.environ.get("FAIRDROP_CS_DB_PORT", str(ports["mysql"]))
    if host != "127.0.0.1" or port != str(ports["mysql"]):
        raise RuntimeError("customer-service database endpoint is outside the instance")
    return lease


def run(command, work, stack):
    project = "fairdrop-test-" + secrets.token_hex(12)
    # No caller-supplied compose files, project, profiles or published ports.
    listeners = {role: stack.enter_context(socket.socket()) for role in ROUTES}
    for listener in listeners.values():
        listener.bind(("127.0.0.1", 0))
    ports = {role: listener.getsockname()[1] for role, listener in listeners.items()}
    ticket = work / "instance.sock"
    overlay = work / "compose.yml"
    config_text = ["services:"]
    for name in SERVICES:
        config_text.extend(["  " + name + ":", "    ports: !reset []"])
        if name == "mysql":
            config_text.extend(["    labels:", "      org.fairdrop.test.ports: '" + json.dumps(ports) + "'",
                                "      org.fairdrop.test.ticket: '" + str(ticket) + "'"])
        if name == "rabbitmq":
            config_text.extend(["    mem_limit: 1536m", "    memswap_limit: 1536m"])
    config_text.extend(["  tunnel:", "    build: " + json.dumps(str(ROOT / "docker/test-tunnel")),
                        "    mem_limit: 64m", "    init: true"])
    config_text.extend(["networks:", "  default:", "    internal: true"])
    overlay.write_text("\n".join(config_text) + "\n")
    plugin = subprocess.run(["docker", "compose", "version"], capture_output=True).returncode == 0
    compose = (["docker", "compose"] if plugin else ["docker-compose"]) + [
        "-p", project, "-f", str(ROOT / "docker-compose.yml"), "-f", str(overlay)]
    project_label = "com.docker.compose.project=" + project
    for kind in ("container", "volume", "network"):
        if output("docker", kind, "ls", "-q", *(["-a"] if kind == "container" else []),
                  "--filter", "label=" + project_label):
            raise RuntimeError("test project already exists")
    # These are the only volumes the base Compose file can mount for the services.
    config = json.loads(output(*compose, "config", "--format", "json"))
    network = config["networks"]["default"]
    if network.get("external") or not network.get("internal") or network["name"] != project + "_default":
        raise RuntimeError("test network is not private")
    volumes = set()
    for name in (*SERVICES, "tunnel"):
        service = config["services"][name]
        if service.get("ports") or set(service["networks"]) != {"default"}:
            raise RuntimeError("unexpected published port or network on " + name)
        for mount in service.get("volumes", []):
            if mount["type"] == "volume":
                vol = config["volumes"][mount["source"]]
                if vol.get("external") or vol["name"] != project + "_" + mount["source"]:
                    raise RuntimeError("test volume is not private")
                volumes.add(vol["name"])
            elif mount["type"] != "bind" or not mount.get("read_only"):
                raise RuntimeError("test bind mounts must be read-only")
    for kind, names in (("volume", volumes), ("network", [network["name"]]), ("image", [project + "-tunnel"])):
        for name in names:
            if subprocess.run(["docker", kind, "inspect", name], capture_output=True).returncode == 0:
                raise RuntimeError("test resource already exists: " + name)
    try:
        subprocess.run([*compose, "up", "-d", "--wait", *SERVICES, "tunnel"], check=True)
        ids = {name: output(*compose, "ps", "-q", name) for name in (*SERVICES, "tunnel")}
        inspections = inspect_instance(project, ids)
        for mount in (m for info in inspections for m in info["Mounts"] if m["Type"] == "volume"):
            if mount["Name"] not in volumes:
                raise RuntimeError("unexpected mounted volume")
        for vol in json.loads(output("docker", "volume", "inspect", *sorted(volumes))):
            if vol["Labels"].get("com.docker.compose.project") != project:
                raise RuntimeError("volume is not owned by this project")
        with contextlib.ExitStack() as stack:
            connection = tunnel(stack, work, ids["tunnel"], listeners)
            control = socketserver.UnixStreamServer(str(ticket), Proof)
            control.tunnel = connection
            control.evidence = (json.dumps(dict(project=project, containers=ids, ports=ports))
                                + "\n").encode()
            serve(stack, control)
            env = os.environ.copy()
            env["FAIRDROP_TEST_INSTANCE"] = str(ticket)
            env.update({"FAIRDROP_TEST_" + key.upper() + "_PORT": str(value)
                        for key, value in ports.items()})
            print(f"Disposable instance {project} mysql={ids['mysql']} loopback={ports['mysql']}",
                  flush=True)
            with subprocess.Popen(command, env=env) as child:
                while child.poll() is None:
                    if connection.poll() is not None:
                        child.terminate()
                        raise RuntimeError("private test tunnel exited")
                    time.sleep(.1)
                return child.returncode
    finally:
        subprocess.run([*compose, "down", "--volumes", "--timeout", "10"], check=True)
        image = project + "-tunnel"
        if subprocess.run(["docker", "image", "inspect", image], capture_output=True).returncode == 0:
            subprocess.run(["docker", "image", "rm", image], check=True)


if __name__ == "__main__":
    if sys.argv[1:] == ["--cs-routes"]:
        lease = cs_routes()
        # Configuration for the bench JVM is generated from this lease. Reject external Spring
        # sources before the admin client creates a database, including JVM option injection.
        overrides = ("SPRING_", "FAIRDROP_DB_", "FAIRDROP_REDIS_", "FAIRDROP_RABBITMQ_",
                     "FAIRDROP_REGISTRATION_MANAGEMENT_", "FAIRDROP_CS_DB_NAME")
        if any(k.startswith(overrides) for k in os.environ) or any(
                re.search(r"-D(?:spring\.(?!test\.)|fairdrop\.(?:test\.|registration\.management))", os.getenv(k, ""), re.I)
                for k in ("JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS", "JDK_JAVA_OPTIONS")):
            sys.exit("external database or Spring override for customer-service test")
        print(json.dumps(lease))
        sys.exit(0)
    if len(sys.argv) == 3 and sys.argv[1] == "--cs-contract":
        name = sys.argv[2]
        if not re.fullmatch(r"fd_cs_contract_[0-9]+", name) or os.getenv("FAIRDROP_CS_DB_NAME", name) != name:
            sys.exit("unexpected customer-service contract database")
        print(cs_routes()["containers"]["mysql"])
        sys.exit(0)
    if len(sys.argv) < 2:
        sys.exit("usage: scripts/test-instance.py COMMAND [ARG ...]")
    signal.signal(signal.SIGTERM, lambda *_: sys.exit(143))
    with tempfile.TemporaryDirectory(prefix="fairdrop-test-", dir="/tmp") as folder, contextlib.ExitStack() as stack:
        sys.exit(run(sys.argv[1:], Path(folder), stack))
