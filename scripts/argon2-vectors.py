#!/usr/bin/env python3
"""Regenerate Argon2id test vectors with the reference libargon2.

Usage: python3 scripts/argon2-vectors.py
Requires libargon2.so.1 on the system. Output must match Argon2idTest.
"""
import ctypes

lib = ctypes.CDLL("libargon2.so.1")
lib.argon2id_hash_raw.argtypes = (
    [ctypes.c_uint32] * 3
    + [ctypes.c_void_p, ctypes.c_size_t, ctypes.c_void_p, ctypes.c_size_t,
       ctypes.c_void_p, ctypes.c_size_t]
)


def h(pwd: bytes, salt: bytes, t: int, m_kib: int, p: int, out: int = 32) -> str:
    buf = ctypes.create_string_buffer(out)
    rc = lib.argon2id_hash_raw(t, m_kib, p, pwd, len(pwd), salt, len(salt), buf, out)
    assert rc == 0, rc
    return buf.raw.hex()


if __name__ == "__main__":
    print("v1", h(b"password", b"somesalt12345678", 3, 32768, 1))
    print("v2", h(b"2580", bytes(range(16)), 3, 32768, 1))
    print("v3", h(b"\x01" * 32, b"\x02" * 16, 3, 32, 4))
    print("v4", h("كلمة-سر-طويلة".encode(), b"\xff" * 16, 2, 19456, 1))
    print("v5", h(b"password", b"somesalt12345678", 1, 64, 2, 16))
