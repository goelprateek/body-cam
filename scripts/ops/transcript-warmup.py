#!/usr/bin/env python3
"""Warm up the faster-whisper service with a tiny synthetic audio request."""

from __future__ import annotations

import argparse
import pathlib
import tempfile
import urllib.error
import urllib.request
import uuid
import wave

SAMPLE_RATE = 16_000
CHANNELS = 1
SAMPLE_WIDTH_BYTES = 2
DEFAULT_SAMPLE_SECONDS = 1.0


def build_silent_wav(path: pathlib.Path, sample_seconds: float) -> None:
    frame_count = max(1, int(SAMPLE_RATE * sample_seconds))
    with wave.open(str(path), "wb") as wav_file:
        wav_file.setnchannels(CHANNELS)
        wav_file.setsampwidth(SAMPLE_WIDTH_BYTES)
        wav_file.setframerate(SAMPLE_RATE)
        wav_file.writeframes(b"\x00\x00" * frame_count)


def multipart_body(fields: dict[str, str], file_field: str, file_path: pathlib.Path) -> tuple[bytes, str]:
    boundary = f"----bodycam-warmup-{uuid.uuid4().hex}"
    chunks: list[bytes] = []

    def append_text(name: str, value: str) -> None:
        chunks.append(f"--{boundary}\r\n".encode("utf-8"))
        chunks.append(
            f'Content-Disposition: form-data; name="{name}"\r\n\r\n{value}\r\n'.encode("utf-8")
        )

    for name, value in fields.items():
        append_text(name, value)

    chunks.append(f"--{boundary}\r\n".encode("utf-8"))
    chunks.append(
        f'Content-Disposition: form-data; name="{file_field}"; filename="{file_path.name}"\r\n'.encode("utf-8")
    )
    chunks.append(b"Content-Type: audio/wav\r\n\r\n")
    chunks.append(file_path.read_bytes())
    chunks.append(b"\r\n")
    chunks.append(f"--{boundary}--\r\n".encode("utf-8"))
    return b"".join(chunks), boundary


def warmup(url: str, model: str, language: str, task: str, timeout_seconds: float, sample_seconds: float) -> None:
    with tempfile.TemporaryDirectory() as temp_dir:
        wav_path = pathlib.Path(temp_dir) / "warmup.wav"
        build_silent_wav(wav_path, sample_seconds)

        body, boundary = multipart_body(
            {
                "model": model,
                "language": language,
                "task": task,
                "response_format": "verbose_json",
                "timestamp_granularities[]": "segment",
            },
            "file",
            wav_path,
        )

        request = urllib.request.Request(url, data=body, method="POST")
        request.add_header("Content-Type", f"multipart/form-data; boundary={boundary}")
        request.add_header("Accept", "application/json")

        try:
            with urllib.request.urlopen(request, timeout=timeout_seconds) as response:
                payload = response.read().decode("utf-8", errors="replace")
                print(f"Warmup completed with HTTP {response.status}; response_bytes={len(payload.encode('utf-8'))}")
        except urllib.error.HTTPError as error:
            error_body = error.read().decode("utf-8", errors="replace")
            raise SystemExit(
                f"Warmup failed with HTTP {error.code}: {error_body.strip() or error.reason}"
            ) from error
        except Exception as error:  # pragma: no cover - container runtime errors are environment-specific
            raise SystemExit(f"Warmup failed: {error}") from error


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description="Warm up the faster-whisper transcript service.")
    parser.add_argument("--url", required=True, help="OpenAI-compatible transcription endpoint URL")
    parser.add_argument("--model", required=True, help="Whisper model name to submit")
    parser.add_argument("--language", default="auto", help="Language hint for the warmup request")
    parser.add_argument("--task", default="transcribe", help="Task to request from the service")
    parser.add_argument("--timeout", type=float, default=120.0, help="HTTP timeout in seconds")
    parser.add_argument(
        "--sample-seconds",
        type=float,
        default=DEFAULT_SAMPLE_SECONDS,
        help="Length of the synthetic silent audio clip",
    )
    return parser.parse_args()


def main() -> None:
    args = parse_args()
    warmup(args.url, args.model, args.language, args.task, args.timeout, args.sample_seconds)


if __name__ == "__main__":
    main()
