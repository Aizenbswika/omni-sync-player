import socket
import time

PORT = 50005
sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
sock.bind(("0.0.0.0", PORT))
sock.settimeout(2.0)

print(f"[LISTENING] UDP :{PORT}")
while True:
    try:
        data, addr = sock.recvfrom(4096)
        print(f"[RX] {len(data)} bytes from {addr[0]}:{addr[1]} @ {time.time():.3f}")
    except socket.timeout:
        print("[WAIT] No packets yet...")
