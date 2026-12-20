"""Send one raw message to an Artemis address over STOMP (port 61616 speaks STOMP too).

A STOMP frame with a content-length header reaches JMS consumers as a BytesMessage, so this can replay
stored Avro payloads byte-for-byte (duplicate tests) or inject garbage (poison / DLQ tests).

    python stomp_send.py --address doserunner.events --hex <payload-hex> --header eventType=OrderValidated ...
"""
import argparse
import socket
import sys


def frame(command, headers, body=b""):
    head = command + "\n" + "".join(f"{k}:{v}\n" for k, v in headers.items()) + "\n"
    return head.encode() + body + b"\0"


def read_frame(sock):
    data = b""
    while b"\0" not in data:
        chunk = sock.recv(4096)
        if not chunk:
            raise ConnectionError("broker closed the connection")
        data += chunk
    return data.split(b"\0", 1)[0].decode(errors="replace")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--host", default="localhost")
    parser.add_argument("--port", type=int, default=61616)
    parser.add_argument("--user", default="artemis")
    parser.add_argument("--password", default="artemis")
    parser.add_argument("--address", required=True)
    parser.add_argument("--routing", default="MULTICAST", choices=["MULTICAST", "ANYCAST"])
    payload = parser.add_mutually_exclusive_group(required=True)
    payload.add_argument("--hex")
    payload.add_argument("--text")
    parser.add_argument("--header", action="append", default=[], help="name=value, becomes a message property")
    args = parser.parse_args()

    body = bytes.fromhex(args.hex) if args.hex is not None else args.text.encode()
    headers = {
        "destination": args.address,
        "destination-type": args.routing,
        "persistent": "true",
        "content-length": str(len(body)),
        "receipt": "sent-1",
    }
    for item in args.header:
        name, _, value = item.partition("=")
        headers[name] = value

    with socket.create_connection((args.host, args.port), timeout=10) as sock:
        sock.sendall(frame("CONNECT", {"accept-version": "1.2", "host": "0.0.0.0",
                                       "login": args.user, "passcode": args.password}))
        reply = read_frame(sock)
        if not reply.startswith("CONNECTED"):
            sys.exit("STOMP connect refused: " + reply.splitlines()[0])
        sock.sendall(frame("SEND", headers, body))
        reply = read_frame(sock)
        if not reply.startswith("RECEIPT"):
            sys.exit("STOMP send refused: " + reply)
        sock.sendall(frame("DISCONNECT", {}))


if __name__ == "__main__":
    main()
