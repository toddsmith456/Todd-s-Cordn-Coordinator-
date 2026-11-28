"""Check that a signed APK contains the requested, correctly typed JNI library."""
import struct
import sys
import zipfile

apk, abi = sys.argv[1:]
android_abi, elf_class, machine = {
    'arm64': ('arm64-v8a', 2, 183),
    'armv7': ('armeabi-v7a', 1, 40),
}[abi]
name = f'lib/{android_abi}/libcordn_coordinator_app.so'
with zipfile.ZipFile(apk) as archive:
    info = archive.getinfo(name)
    with archive.open(info) as native:
        header = native.read(20)
    if (len(header) != 20 or header[:4] != b'\x7fELF' or header[4] != elf_class
            or header[5] != 1 or struct.unpack('<H', header[18:20])[0] != machine):
        raise SystemExit(f'Invalid native binary for {abi}: {name}')
print(f'Verified {abi} native binary: {name}')
