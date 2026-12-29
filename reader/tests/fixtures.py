"""uv run --with cryptography --with FATtools reader/tests/fixtures.py OUTPUT_DIR"""
import os
import subprocess
import sys
import tempfile
from pathlib import Path
from cryptography.hazmat.primitives.ciphers import Cipher, algorithms, modes
from FATtools import Volume


def run(*args, **kw):
    subprocess.run(args, check=True, **kw)


out = Path(sys.argv[1]).resolve()
out.mkdir(exist_ok=True, parents=True)
with tempfile.TemporaryDirectory() as temp:
    os.chdir(temp)
    Path("files").mkdir()
    video = Path("files/test.mp4")
    run("ffmpeg", "-loglevel", "error", "-f", "lavfi", "-i",
        "testsrc2=size=320x240:rate=24", "-t", "45", "-c:v", "libx264", str(video))
    (out / video.name).write_bytes(video.read_bytes())
    for name, codec in [("vp9.webm", "libvpx-vp9"), ("mpeg4.avi", "mpeg4"), ("hevc.mkv", "libx265")]:
        run("ffmpeg", "-loglevel", "error", "-i", str(video), "-t", "20", "-c:v", codec,
            "files/"+name)
    for fs, version in [("exfat", 2), ("ext4", 2), ("fat", 1)]:
        with open("disk.img", "wb") as disk:
            disk.truncate(32 << 20)
        if fs == "ext4":
            run("mkfs.ext4", "-q", "-d", "files", "disk.img")
        elif fs == "fat":
            run("mkfs.fat", "disk.img")
            run("mcopy", "-i", "disk.img", str(video), "::test.mp4")
        else:
            run("mkfs.exfat", "disk.img")
            root = Volume.vopen("disk.img", "r+b")
            for item in sorted(Path("files").iterdir()):
                f = root.create(item.name)
                f.write(item.read_bytes())
                f.close()
            Volume.vclose(root)
            run("fsck.exfat", "-n", "disk.img")
        key = os.urandom(64)
        Path("key").write_bytes(key)
        image = out / (fs + ".luks")
        with image.open("xb") as dest:
            dest.truncate(64 << 20)
        options = ["--pbkdf", "argon2id", "--pbkdf-memory", "32768",
                   "--pbkdf-force-iterations", "4", "--sector-size", "512"] if version == 2 else ["--iter-time", "50"]
        run("cryptsetup", "luksFormat", "--batch-mode", "--type", f"luks{version}",
            "--offset", "32768", "--volume-key-file", "key", "--key-size", "512",
            "--cipher", "aes-xts-plain64", *options, image, "-", input=b"prueba")
        with image.open("r+b") as dest, open("disk.img", "rb") as disk:
            dest.seek(16 << 20)
            for i in range(65536):
                enc = Cipher(algorithms.AES(key), modes.XTS(i.to_bytes(16, "little"))).encryptor()
                dest.write(enc.update(disk.read(512)) + enc.finalize())
