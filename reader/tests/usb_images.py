"""Wrap the exFAT LUKS fixture in an external exFAT filesystem and two disk layouts."""
from pathlib import Path
import shutil
import subprocess
import sys
from FATtools import Volume

root = Path(sys.argv[1]).resolve()
raw = root / "usb.img"
with raw.open("xb") as stream:
    stream.truncate(96 << 20)
subprocess.run(["mkfs.exfat", raw], check=True)
volume = Volume.vopen(str(raw), "r+b")
folder = volume.mkdir("media")
f = folder.create("video.luks")
with (root / "exfat.luks").open("rb") as source:
    while block := source.read(1 << 20):
        f.write(block)
f.close()
Volume.vclose(volume)
subprocess.run(["fsck.exfat", "-n", raw], check=True)
for scheme, code in [("dos", "7"), ("gpt", "EBD0A0A2-B9E5-4433-87C0-68B6B72699C7")]:
    disk = root / (scheme + ".img")
    with disk.open("xb") as stream:
        stream.truncate(100 << 20)
    table = f"label: {scheme}\nstart=2048, size=196608, type={code}\n"
    subprocess.run(["sfdisk", "--quiet", disk], input=table, text=True, check=True)
    with raw.open("rb") as src, disk.open("r+b") as dest:
        dest.seek(1 << 20)
        shutil.copyfileobj(src, dest)
