#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later

from contextlib import ExitStack
import errno
import os
from pathlib import Path
import socket
import subprocess
import sys
import tempfile

REPO = Path(__file__).resolve().parents[3]
LINUX = sys.platform.startswith("linux")
SOURCE = REPO / "tools/display-relay.c" if LINUX else Path(__file__).with_name("darwin_relay.c")


def child(stack, exe, root, name):
    kind = socket.SOCK_SEQPACKET if LINUX else socket.SOCK_STREAM
    tx, rx = socket.socketpair(type=kind)
    stack.callback(tx.close)
    tx.settimeout(2)
    with rx:
        env = dict(os.environ, FIX086_SOCKET_DIR=root)
        env.pop("IDROID_DISPLAY_SOCKET", None)
        if name is not None:
            env["IDROID_DISPLAY_SOCKET"] = name
        process = subprocess.Popen([str(exe), str(rx.fileno())], pass_fds=(rx.fileno(),), env=env,
                                   stderr=subprocess.PIPE)
    stack.callback(reap, process)
    return process, tx


def reap(process):
    if process.poll() is None:
        process.kill()
    process.wait(timeout=3)
    process.stderr.close()


def address(root, name):
    return "\0" + name if LINUX else str(Path(root) / name)


def listener(stack, addr):
    kind = socket.SOCK_SEQPACKET if LINUX else socket.SOCK_STREAM
    server = stack.enter_context(socket.socket(socket.AF_UNIX, kind))
    server.bind(addr)
    server.listen()
    server.settimeout(2)
    if not LINUX:
        stack.callback(Path(addr).unlink, missing_ok=True)
    return server


def has_no_connection(server):
    server.settimeout(0.15)
    try:
        connection, _ = server.accept()
        connection.close()
        raise AssertionError("unexpected connection")
    except socket.timeout:
        pass
    finally:
        server.settimeout(2)


def exchange(stack, server, host, message):
    peer, _ = server.accept()
    stack.callback(peer.close)
    peer.settimeout(2)
    host.sendall(message)
    assert peer.recv(128) == message
    peer.sendall(message.upper())
    assert host.recv(128) == message.upper()
    return peer


def main():
    with tempfile.TemporaryDirectory(prefix="f86-", dir="/tmp") as root, ExitStack() as stack:
        # /tmp may be a symlink on Darwin. The mapped sockaddr stays within sun_path.
        exe = Path(root) / "relay"
        subprocess.run(["cc", "-std=gnu11", "-Wall", "-Wextra", "-Werror", str(SOURCE), "-o", str(exe)],
                       check=True)
        name_a = "idroid-display-10086-" + "a" * 64
        name_b = "idroid-display-10087-" + "b" * 64
        addr_a, addr_b = address(root, name_a), address(root, name_b)
        a = listener(stack, addr_a)
        b = listener(stack, addr_b)
        legacy = listener(stack, address(root, "idroid-display"))
        proc_a, host_a = child(stack, exe, root, name_a)
        proc_b, host_b = child(stack, exe, root, name_b)
        peer_a = exchange(stack, a, host_a, b"first")
        exchange(stack, b, host_b, b"second")
        for invalid in (None, "", "idroid-display", name_a + "c" * 108, "idroid-display-a/b"):
            proc, _ = child(stack, exe, root, invalid)
            assert proc.wait(timeout=2) == 2
        wrong, _ = child(stack, exe, root, "idroid-display-10088-unused")
        has_no_connection(a)
        has_no_connection(b)
        has_no_connection(legacy)
        assert wrong.poll() is None  # still waiting on its own address

        proc_a.kill()
        proc_a.wait(timeout=2)
        assert peer_a.recv(128) == b""
        a.close()
        if not LINUX:
            Path(addr_a).unlink()
        retry, retry_host = child(stack, exe, root, name_a)
        with socket.socket(socket.AF_UNIX, socket.SOCK_SEQPACKET if LINUX else socket.SOCK_STREAM) as probe:
            try:
                probe.connect(addr_a)
                raise AssertionError("closed listener still accepting")
            except OSError as error:
                assert error.errno in (errno.ENOENT, errno.ECONNREFUSED)
        replacement = listener(stack, addr_a)
        exchange(stack, replacement, retry_host, b"restarted").close()
        assert retry.wait(timeout=2) == 3
        assert proc_b.poll() is None
        has_no_connection(legacy)
    mode = "Linux abstract SOCK_SEQPACKET" if LINUX else "Darwin address shim + real filesystem Unix sockets"
    print(f"display isolation: PASS ({mode})")


if __name__ == "__main__":
    main()
