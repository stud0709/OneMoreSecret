# OneMoreSecret v1.2

You can now use a PIN on your phone to run a script you have set up in [omsCompanion 1.2](https://github.com/stud0709/oms_companion). One PIN can trigger actions on several computers. You can also receive the result and download encrypted attachments.

## Before updating

- Update the phone and companion together. If you use [oms4web](https://stud0709.github.io/oms4web/), save your changes, finish any key exchange, reload the page and choose **Update** when prompted.
- Recreate temporary Nostr pairings made with older versions. The phone sets a fixed 12-hour deadline at pairing. Messages and restarts do not extend it.
- Existing keys, backups and encrypted files need no conversion for this release. Remote actions have separate enrollments that survive temporary pairing expiry.

## Run a remote action

1. Arm a harmless test script in the companion and scan its enrollment QR with OneMoreSecret. Keep the computer awake and the companion running.
2. Choose **Action PIN** to run the script independently of app unlock. You can require biometric confirmation. Long-press the scanner's lock button to open the keypad while a binding is enabled.
3. Check **Settings → Remote execution → Recent deliveries** for the result, console output and attachments. Acknowledgment means the companion accepted the request. Wait for the final outcome before repeating an action. Each PIN entry creates a new request.

The phone keeps results for the current app session. Download or save attachments you need. The companion can keep a separate record of output and attachment keys. Enable record encryption there if those details are sensitive.

## Manage enrolled computers

Enable, disable or revoke actions from either device. Controls on the phone affect every action in that binding, including other enrolled copies of those actions. The companion controls one action at a time. **Confirmed** shows the time of the companion's signed state update when available. It does not indicate that the computer is currently online.

If you tested a build from before synchronization was added, open **Edit** on each existing binding once to initialize it. You can then cancel the edit.

**Panic deletes local keys and bindings.** Panic actions are silent and delivery depends on connectivity. Local deletion proceeds even if the computer cannot be reached. Use a separate action PIN for testing.

See the [remote execution guide](https://github.com/stud0709/OneMoreSecret/wiki/Remote-Execution) for setup, limits and recovery guidance.
