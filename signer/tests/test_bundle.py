from __future__ import annotations

import json
import subprocess
from pathlib import Path
from typing import Any

import pytest

from lightsigner.bundle import build_bundle, load_json, validate_bundle, verify_bundle
from lightsigner.__main__ import main
from lightsigner.errors import SignerError
from lightsigner.tools import resolve_tool


OPENSSL = resolve_tool("openssl")
HASH_A = "a" * 64
HASH_B = "b" * 64


def test_signed_payload_prefix_bytes() -> None:
    from lightsigner.bundle_format import SIGNED_PAYLOAD_PREFIX

    assert SIGNED_PAYLOAD_PREFIX == b"lightos-trust-bundle-v1\x00"


@pytest.mark.parametrize("ending", [b"\n", b"\r\n", b""])
def test_separator_line_endings(ending: bytes, monkeypatch: Any) -> None:
    import runpy
    from lightsigner import bundle_format

    monkeypatch.setattr(Path, "read_bytes", lambda _: b"lightos-trust-bundle-v1" + ending)
    loaded = runpy.run_path(bundle_format.__file__)
    assert loaded["SIGNED_PAYLOAD_PREFIX"] == b"lightos-trust-bundle-v1\x00"


@pytest.mark.parametrize("bad_kind", ["ec", "junk", "missing"])
@pytest.mark.parametrize("bad_first", [True, False])
def test_invalid_pin_rejected_in_any_order(tmp_path: Path, keypair: tuple[Path, Path], bad_kind: str, bad_first: bool) -> None:
    private, public = keypair
    bundle, signature = build(tmp_path, private)
    bad = tmp_path / "bad.pem"
    if bad_kind == "ec":
        ec_private = tmp_path / "ec-private.pem"
        subprocess.run([OPENSSL, "genpkey", "-algorithm", "EC", "-pkeyopt", "ec_paramgen_curve:P-256", "-out", ec_private], check=True)
        subprocess.run([OPENSSL, "pkey", "-in", ec_private, "-pubout", "-out", bad], check=True)
    elif bad_kind == "junk":
        bad.write_text("not a key")
    pins = [bad, public] if bad_first else [public, bad]
    assert_code("invalid_bundle_key", lambda: verify_bundle(bundle=bundle, signature=signature, public_keys=pins, openssl=OPENSSL))


@pytest.fixture
def keypair(tmp_path: Path) -> tuple[Path, Path]:
    private = tmp_path / "private.pem"
    public = tmp_path / "public.pem"
    subprocess.run([OPENSSL, "genpkey", "-algorithm", "Ed25519", "-out", private], check=True)
    subprocess.run([OPENSSL, "pkey", "-in", private, "-pubout", "-out", public], check=True)
    return private, public


def portal(version: int = 1) -> dict[str, Any]:
    return {
        "version": version,
        "issuedAt": "2026-08-25T00:00:00Z",
        "allow": [{
            "toolId": "com.example.tool",
            "signerSha256": HASH_A,
            "minVersionCode": 3,
        }],
        "purge": [{"toolId": "com.bad.tool", "reason": "compromised"}],
        "trustedStampCerts": [HASH_A],
        "revokedStampCerts": [HASH_B],
    }


def write_json(path: Path, value: Any) -> None:
    path.write_text(json.dumps(value), encoding="utf-8")


def build(tmp_path: Path, private: Path, value: dict[str, Any] | None = None) -> tuple[Path, Path]:
    portal_path = tmp_path / "portal.json"
    write_json(portal_path, value or portal())
    output = tmp_path / "out"
    build_bundle(portal=portal_path, output_dir=output, private_key=private, openssl=OPENSSL)
    return output / "bundle.json", output / "bundle.sig"


def assert_code(code: str, action: Any) -> None:
    with pytest.raises(SignerError) as failure:
        action()
    assert failure.value.code == code


def test_build_and_verify_round_trip(tmp_path: Path, keypair: tuple[Path, Path]) -> None:
    private, public = keypair
    bundle, signature = build(tmp_path, private)
    result = verify_bundle(bundle=bundle, signature=signature, public_keys=[public], openssl=OPENSSL)
    assert result["version"] == 1


def test_build_reads_all_portal_fields(tmp_path: Path, keypair: tuple[Path, Path]) -> None:
    private, _ = keypair
    bundle, _ = build(tmp_path, private)
    result = load_json(bundle)
    for field in ("allow", "purge", "trustedStampCerts", "revokedStampCerts"):
        assert result[field] == portal()[field]


def test_build_requires_increasing_version(tmp_path: Path, keypair: tuple[Path, Path]) -> None:
    private, _ = keypair
    build(tmp_path, private, portal(2))
    assert_code("bundle_version_not_newer", lambda: build(tmp_path, private, portal(2)))
    assert_code("bundle_version_not_newer", lambda: build(tmp_path, private, portal(1)))


def test_build_preserves_purges_in_existing_output(tmp_path: Path, keypair: tuple[Path, Path]) -> None:
    private, _ = keypair
    bundle, signature = build(tmp_path, private)
    original = bundle.read_bytes(), signature.read_bytes()
    candidate = {**portal(2), "purge": []}
    assert_code("missing_previous_purge", lambda: build(tmp_path, private, candidate))
    assert (bundle.read_bytes(), signature.read_bytes()) == original


def test_cli_preserves_purges_from_explicit_previous_bundle(
    tmp_path: Path, keypair: tuple[Path, Path], capsys: Any,
) -> None:
    private, public = keypair
    previous, _ = build(tmp_path, private)
    source = tmp_path / "portal.json"
    output = tmp_path / "new-output"
    command = [
        "bundle", "build", "--portal", str(source), "--output-dir", str(output),
        "--private-key", str(private), "--previous-bundle", str(previous),
        "--openssl", str(OPENSSL),
    ]
    new_purge = {"toolId": "com.other.tool", "reason": "recalled"}
    write_json(source, {**portal(2), "purge": [new_purge]})
    assert main(command) == 1
    assert "missing_previous_purge: bundle drops purged tool IDs: com.bad.tool" in capsys.readouterr().err
    assert not output.exists()

    candidate = portal(2)
    candidate["purge"].append(new_purge)
    write_json(source, candidate)
    assert main(command) == 0
    result = verify_bundle(
        bundle=output / "bundle.json", signature=output / "bundle.sig", public_keys=[public], openssl=OPENSSL,
    )
    assert result["purge"] == candidate["purge"]


@pytest.mark.parametrize("edit", [lambda value: value + b" ", lambda value: value.replace(b"com.example.tool", b"com.example.toom")])
def test_verify_rejects_edited_bytes(tmp_path: Path, keypair: tuple[Path, Path], edit: Any) -> None:
    private, public = keypair
    bundle, signature = build(tmp_path, private)
    bundle.write_bytes(edit(bundle.read_bytes()))
    assert_code(
        "invalid_bundle_signature",
        lambda: verify_bundle(bundle=bundle, signature=signature, public_keys=[public], openssl=OPENSSL),
    )


def test_verify_rejects_foreign_key(tmp_path: Path, keypair: tuple[Path, Path]) -> None:
    private, _ = keypair
    bundle, signature = build(tmp_path, private)
    foreign_private = tmp_path / "foreign-private.pem"
    foreign_public = tmp_path / "foreign-public.pem"
    subprocess.run([OPENSSL, "genpkey", "-algorithm", "Ed25519", "-out", foreign_private], check=True)
    subprocess.run([OPENSSL, "pkey", "-in", foreign_private, "-pubout", "-out", foreign_public], check=True)
    assert_code(
        "invalid_bundle_signature",
        lambda: verify_bundle(bundle=bundle, signature=signature, public_keys=[foreign_public], openssl=OPENSSL),
    )


def test_verify_rejects_signature_without_domain_separator(tmp_path: Path, keypair: tuple[Path, Path]) -> None:
    private, public = keypair
    bundle, signature = build(tmp_path, private)
    result = subprocess.run(
        [OPENSSL, "pkeyutl", "-sign", "-rawin", "-inkey", private, "-in", bundle],
        capture_output=True,
        check=True,
    )
    signature.write_bytes(result.stdout)
    assert_code(
        "invalid_bundle_signature",
        lambda: verify_bundle(bundle=bundle, signature=signature, public_keys=[public], openssl=OPENSSL),
    )


@pytest.mark.parametrize("extra", [
    {"match": {"toolId": "com.bad.tool"}},
    {"action": "purge"},
    {"signerSha256": HASH_A},
    {"versionCode": 1},
    {"apkSha256": HASH_B},
])
def test_rejects_extra_purge_fields(extra: dict[str, Any]) -> None:
    value = {"schemaVersion": 1, **portal()}
    value["purge"][0].update(extra)
    assert_code("unknown_bundle_field", lambda: validate_bundle(value))


def test_rejects_legacy_bundle_fields() -> None:
    value = {"schemaVersion": 1, **portal(), "block": []}
    assert_code("unknown_bundle_field", lambda: validate_bundle(value))
    del value["block"]
    value["allow"][0]["approvedArtifacts"] = [{"buildId": "build_01"}]
    assert_code("unknown_bundle_field", lambda: validate_bundle(value))


@pytest.mark.parametrize("missing", ["toolId", "signerSha256", "minVersionCode"])
def test_rejects_missing_allow_field(missing: str) -> None:
    value = {"schemaVersion": 1, **portal()}
    del value["allow"][0][missing]
    assert_code("missing_bundle_field", lambda: validate_bundle(value))


@pytest.mark.parametrize("min_version_code", [-1, 2**63, 1.0, "3", True, None])
def test_rejects_invalid_min_version_code(min_version_code: Any) -> None:
    value = {"schemaVersion": 1, **portal()}
    value["allow"][0]["minVersionCode"] = min_version_code
    assert_code("invalid_bundle_structure", lambda: validate_bundle(value))


def test_rejects_duplicate_json_key(tmp_path: Path) -> None:
    duplicate = tmp_path / "duplicate.json"
    duplicate.write_text('{"version": 1, "nested": {"x": 1, "x": 2}}', encoding="utf-8")
    assert_code("duplicate_json_key", lambda: load_json(duplicate))


def test_rejects_newer_schema() -> None:
    value = {"schemaVersion": 2, **portal()}
    assert_code("unsupported_schema_version", lambda: validate_bundle(value))


def test_failed_signing_preserves_pair_and_allows_retry(tmp_path: Path, keypair: tuple[Path, Path]) -> None:
    private, public = keypair
    bundle, signature = build(tmp_path, private)
    original = bundle.read_bytes(), signature.read_bytes()
    assert_code("invalid_bundle_key", lambda: build(tmp_path, tmp_path / "missing.pem", portal(2)))
    assert (bundle.read_bytes(), signature.read_bytes()) == original
    build(tmp_path, private, portal(2))
    assert verify_bundle(bundle=bundle, signature=signature, public_keys=[public], openssl=OPENSSL)["version"] == 2


@pytest.mark.parametrize("reason", ["", [], {}, None, 1, True])
def test_malformed_purge_reason_has_typed_failure(reason: Any) -> None:
    value = {"schemaVersion": 1, **portal()}
    value["purge"][0]["reason"] = reason
    assert_code("invalid_bundle_structure", lambda: validate_bundle(value))


@pytest.mark.parametrize("issued_at", ["yesterday", "2026-02-30T00:00:00Z", "2026-01-01T24:00:00Z"])
def test_invalid_timestamp(issued_at: str) -> None:
    value = {"schemaVersion": 1, **portal(), "issuedAt": issued_at}
    assert_code("invalid_issued_at", lambda: validate_bundle(value))


def test_newer_schema_with_unknown_field() -> None:
    assert_code("unsupported_schema_version", lambda: validate_bundle({"schemaVersion": 2, "future": True}))


def test_portal_unknown_field_rejected(tmp_path: Path, keypair: tuple[Path, Path]) -> None:
    assert_code("unknown_bundle_field", lambda: build(tmp_path, keypair[0], {**portal(), "typo": []}))


def test_deep_json_rejected(tmp_path: Path) -> None:
    source = tmp_path / "deep.json"
    source.write_text("[" * 2000 + "0" + "]" * 2000)
    assert_code("invalid_json", lambda: load_json(source))


def test_later_pinned_key_and_signed_duplicate(tmp_path: Path, keypair: tuple[Path, Path]) -> None:
    private, public = keypair
    bundle, signature = build(tmp_path, private)
    foreign = Path(__file__).parent / "vectors/bundle/INSECURE-foreign-public.pem"
    assert verify_bundle(bundle=bundle, signature=signature, public_keys=[foreign, public], openssl=OPENSSL)["version"] == 1
    bundle.write_bytes(b'{"schemaVersion":1,"schemaVersion":1}')
    signature.write_bytes(_sign_for_test(bundle.read_bytes(), private, tmp_path))
    assert_code("duplicate_json_key", lambda: verify_bundle(bundle=bundle, signature=signature, public_keys=[public], openssl=OPENSSL))


def test_non_ed25519_keys_rejected(tmp_path: Path, keypair: tuple[Path, Path]) -> None:
    from lightsigner.bundle import _sign, _require_ed25519

    private = tmp_path / "ec.pem"
    public = tmp_path / "ec-public.pem"
    subprocess.run([OPENSSL, "genpkey", "-algorithm", "EC", "-pkeyopt", "ec_paramgen_curve:P-256", "-out", private], check=True)
    subprocess.run([OPENSSL, "pkey", "-in", private, "-pubout", "-out", public], check=True)
    assert_code("invalid_bundle_key", lambda: _sign(OPENSSL, private, b"test"))
    assert_code("invalid_bundle_key", lambda: _require_ed25519(OPENSSL, public, public=True))


def test_cli_io_error(tmp_path: Path, keypair: tuple[Path, Path], capsys: Any) -> None:
    source = tmp_path / "portal.json"
    write_json(source, portal())
    output = tmp_path / "file"
    output.write_text("occupied")
    assert main(["bundle", "build", "--portal", str(source), "--output-dir", str(output), "--private-key", str(keypair[0])]) == 1
    assert "io_error:" in capsys.readouterr().err


def test_schema_version_bounds_match_runtime() -> None:
    from lightsigner.bundle_format import FORMAT_ROOT

    schema = load_json(FORMAT_ROOT / "bundle-schema-v1.json")
    value = {"schemaVersion": 1, **portal()}
    constraint = schema["properties"]["version"]
    for limit in (constraint["minimum"], constraint["maximum"]):
        value["version"] = limit
        validate_bundle(value)
    for outside in (constraint["minimum"] - 1, constraint["maximum"] + 1):
        value["version"] = outside
        assert_code("invalid_bundle_structure", lambda: validate_bundle(value))


@pytest.mark.parametrize("timestamp", ["2026-09-08T00:00:00Z", "2026-09-08", "2026-09-08T00:00:00+00:00", "2026-09-08T00:00:00.1Z"])
def test_schema_timestamp_shape_matches_runtime(timestamp: str) -> None:
    import re
    from lightsigner.bundle_format import FORMAT_ROOT

    constraint = load_json(FORMAT_ROOT / "bundle-schema-v1.json")["properties"]["issuedAt"]
    value = {"schemaVersion": 1, **portal(), "issuedAt": timestamp}
    if re.fullmatch(constraint["pattern"], timestamp):
        validate_bundle(value)
    else:
        assert_code("invalid_issued_at", lambda: validate_bundle(value))


def test_checked_in_vectors() -> None:
    root = Path(__file__).parent / "vectors" / "bundle"
    public = root / "INSECURE-bundle-public.pem"
    valid = verify_bundle(
        bundle=root / "valid" / "bundle.json",
        signature=root / "valid" / "bundle.sig",
        public_keys=[public],
        openssl=OPENSSL,
    )
    assert valid["version"] == 42
    assert valid["purge"] == [{"toolId": "com.bad.tool", "reason": "compromised"}]
    for name in ("edited-payload", "whitespace-edit", "foreign-key", "no-domain-separator"):
        assert_code(
            "invalid_bundle_signature",
            lambda name=name: verify_bundle(
                bundle=root / name / "bundle.json",
                signature=root / name / "bundle.sig",
                public_keys=[public],
                openssl=OPENSSL,
            ),
        )
    assert_code(
        "unsupported_schema_version",
        lambda: verify_bundle(
            bundle=root / "newer-schema" / "bundle.json",
            signature=root / "newer-schema" / "bundle.sig",
            public_keys=[public],
            openssl=OPENSSL,
        ),
    )
    assert_code(
        "missing_bundle_field",
        lambda: verify_bundle(
            bundle=root / "legacy-allow" / "bundle.json",
            signature=root / "legacy-allow" / "bundle.sig",
            public_keys=[public],
            openssl=OPENSSL,
        ),
    )


@pytest.mark.parametrize("name", ["utf16-le", "utf16-be", "utf32-le", "utf32-be", "utf8-bom"])
@pytest.mark.parametrize("valid_signature", [True, False])
def test_bundle_encoding_contract(name: str, valid_signature: bool, tmp_path: Path, capsys: Any) -> None:
    root = Path(__file__).parent / "vectors" / "bundle"
    bundle = root / name / "bundle.json"
    signature = root / name / "bundle.sig"
    public = root / "INSECURE-bundle-public.pem"
    expected = "invalid_json"
    if not valid_signature:
        signature = tmp_path / "invalid.sig"
        signature.write_bytes(bytes(64))
        expected = "invalid_bundle_signature"

    assert_code(expected, lambda: verify_bundle(
        bundle=bundle, signature=signature, public_keys=[public], openssl=OPENSSL,
    ))
    assert main([
        "bundle", "verify",
        "--bundle-json", str(bundle),
        "--bundle-sig", str(signature),
        "--public-key", str(public),
        "--openssl", str(OPENSSL),
    ]) == 1
    assert f"{expected}:" in capsys.readouterr().err


def test_cli_verify_returns_reason_for_structural_failure(tmp_path: Path, keypair: tuple[Path, Path], capsys: Any) -> None:
    private, public = keypair
    bundle, signature = build(tmp_path, private)
    document = load_json(bundle)
    del document["purge"][0]["toolId"]
    bundle.write_bytes(json.dumps(document).encode())
    signature.write_bytes(_sign_for_test(bundle.read_bytes(), private, tmp_path))
    result = main([
        "bundle", "verify",
        "--bundle-json", str(bundle),
        "--bundle-sig", str(signature),
        "--public-key", str(public),
        "--openssl", str(OPENSSL),
    ])
    assert result == 1
    assert "missing_bundle_field" in capsys.readouterr().err


def _sign_for_test(bundle_bytes: bytes, private: Path, tmp_path: Path) -> bytes:
    from lightsigner.bundle_format import SIGNED_PAYLOAD_PREFIX

    payload = tmp_path / "payload"
    payload.write_bytes(SIGNED_PAYLOAD_PREFIX + bundle_bytes)
    return subprocess.run(
        [OPENSSL, "pkeyutl", "-sign", "-rawin", "-inkey", private, "-in", payload],
        capture_output=True,
        check=True,
    ).stdout
