"""產生彼此不同的大張測試照片（只用標準函式庫）：python3 make-photos.py 資料夾 張數"""
import random, struct, sys, zlib

def chunk(kind, data):
    return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data))

out, count = sys.argv[1], int(sys.argv[2])
W, H, CELL = 2400, 1600, 100
for n in range(count):
    rnd = random.Random(n)
    rows = []
    for _ in range(H // CELL):
        line = b"\0" + b"".join(bytes(rnd.randrange(256) for _ in range(3)) * CELL for _ in range(W // CELL))
        rows.append(line * CELL)
    with open(f"{out}/mo_photo_{n:02d}.png", "wb") as f:
        f.write(b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", W, H, 8, 2, 0, 0, 0))
                + chunk(b"IDAT", zlib.compress(b"".join(rows), 1)) + chunk(b"IEND", b""))
