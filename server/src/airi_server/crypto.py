"""Device key handling: EC P-256 public keys and ECDSA-SHA256 signatures (DER)."""

from __future__ import annotations

import base64
import binascii

from cryptography.exceptions import InvalidSignature
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec


class BadKey(ValueError):
    pass


def load_p256_public_key(spki_b64: str) -> ec.EllipticCurvePublicKey:
    try:
        key = serialization.load_der_public_key(base64.b64decode(spki_b64, validate=True))
    except (ValueError, binascii.Error) as e:
        raise BadKey("public_key is not a base64 DER SubjectPublicKeyInfo") from e
    if not isinstance(key, ec.EllipticCurvePublicKey) or key.curve.name != "secp256r1":
        raise BadKey("public_key must be EC P-256")
    return key


def challenge_message(nonce: bytes, device_id: str) -> bytes:
    """What the device signs: the server nonce bound to its device id."""
    return nonce + device_id.encode()


def verify(spki_b64: str, message: bytes, signature_b64: str) -> bool:
    try:
        key = load_p256_public_key(spki_b64)
        key.verify(
            base64.b64decode(signature_b64, validate=True), message, ec.ECDSA(hashes.SHA256())
        )
        return True
    except (BadKey, InvalidSignature, ValueError, binascii.Error):
        return False
