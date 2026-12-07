# Remote execution protocol

Application ID **14** is a remote-action enrollment body, carried exclusively inside the existing OMS v1 RSA envelope and application framing. It is not a plaintext control application. The Java `RemoteExecution` codec is identical in Android and omsCompanion.

Enrollment uses 32-bit length-prefixed UTF-8 strings/blobs, in this order: action UUID, action name, machine label, random 32-byte topic as lowercase hex, companion Nostr public key as lowercase hex; unsigned 16-bit relay count and relay URLs; 32-byte transport PSK; 32-byte authorized sender Nostr private key; companion RSA public key (X.509 DER); 32-byte armed digest; 32-byte script AES key. URLs must satisfy the existing WSS pairing validation. The complete body is at most 64 KiB and trailing data is rejected. The sender identity is a capability specific to the enrollment, independent of temporary pairings.

The companion persists only the sender public key. The encrypted enrollment envelope may be displayed again, so another OMS holder authorized to decrypt that envelope can import the same capability. Revoke the action on the companion to invalidate all imports.

The script is an ordinary OMS v1 encrypted file (application 3). Its digest is SHA-256 over the codec's unambiguous encoding of a domain string, encrypted snapshot, interpreter, interpreter argument vector, working directory, and timeout. A release capsule is RSA-OAEP using the existing OMS RSA suite, encrypting the 36 ASCII UUID bytes, 32 digest bytes and 32 AES-key bytes. Android creates the capsule during enrollment and discards the plaintext AES key.

Execution is a signed Nostr kind-25000 event tagged `t` with the topic. Content is Base64 of the existing metadata-bound `NostrTransport` encryption using the enrollment PSK. Its JSON is:

```json
{
  "v": 1,
  "type": "remote_execute",
  "msg_id": "<execution UUID>",
  "execution_id": "<execution UUID>",
  "action_id": "<action UUID>",
  "digest": "<Base64 armed digest>",
  "capsule": "<Base64 release capsule>",
  "expires_at": 0,
  "reply_key": "<Base64 random 32-byte execution-specific reply key>"
}
```

`expires_at` is set to the event timestamp plus 45 seconds. Receiver validation permits at most 60 seconds, respects the existing transport freshness window, and rejects expired messages. Execution UUIDs are durably claimed before launch, independently of transport message caching. Retry reuses the entire signed event and execution UUID. A new PIN entry creates new execution UUIDs.

Responses are signed by the enrolled companion identity on the same topic. They use `NostrTransport` encryption with the execution-specific reply key, never the enrollment PSK. Their JSON contains `v`, a fresh `msg_id`, `type: remote_result`, `action_id`, `execution_id`, and `status`. Status is `accepted`, `busy`, `exit:<code>`, `timed_out`, `failed`, or `uncertain`. Only `busy` permits retry of an unclaimed authorization; lost or uncertain results do not authorize re-execution.

The wire framing retains existing OMS/Nostr protocol versions. There is no configuration-version field.

## Remote execution result payloads

Remote execution responses may add output_version (1), stdout, stderr, stdout_truncated, stderr_truncated, attachments, and attachment_errors alongside the existing status/correlation fields. Clients continue accepting old status-only results. The complete result body before transport fields is bounded to 9000 UTF-8 bytes to fit the existing 16 KiB incoming event limit after JSON and Base64 overhead; text is reduced with truncation flags as necessary. Up to four attachment manifests are allowed.

Each manifest has id (v4 UUID), name (safe basename, at most 128 UTF-16 code units), mimetype (lowercase MIME token, at most 100 characters), size (plaintext bytes, 0–10 MiB), url (HTTPS, at most 1024 characters, no credentials or fragment), sha256 (lowercase hexadecimal hash of ciphertext plus tag), key (Base64 32-byte key), nonce (Base64 12-byte nonce), and algorithm ("aes-256-gcm-v1").

Blob bytes are raw AES-256-GCM ciphertext followed by its 16-byte authentication tag. Every attachment uses an independently generated key and nonce. AAD is the concatenation of five blob32 UTF-8 values—"OMS remote attachment v1", execution UUID, attachment UUID, filename, MIME type—followed by the plaintext size as a big-endian signed 64-bit integer. The phone validates size and SHA-256, then authenticates the full blob before any plaintext preview or export. There is no plaintext metadata header on the storage server.

Manifests and output are carried only inside the existing authenticated, execution-specific reply-key encryption, never as public Nostr attachment metadata. Uploads use Blossom PUT /upload with application/octet-stream and X-SHA-256. A signed kind-24242 upload authorization is scoped to the destination server and blob hash with a short expiration. Upload responses must return the exact hash/size and an HTTPS URL; a subsequent GET verifies the complete uploaded blob before source deletion is eligible. No redirect is followed by the uploader or phone downloader.

Captured output and the same manifests are persisted in the existing result ledger under its configured public-key protection. Upload/record failures never silently delete a source. Script exit status remains independent of attachment errors. Original source paths and deletion instructions are companion-local and excluded from the result schema. See the [remote execution guide](../docs/remote-execution.md) for stdout declaration syntax, settings, retention, and UI behavior.

RemoteAttachment.java and the synthetic independent Node-generated fixture protocol/test-vectors/remote-attachment-v1.json are identical in the Android and companion repositories.
