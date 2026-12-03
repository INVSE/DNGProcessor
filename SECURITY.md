# Security Policy

## Supported versions

Security fixes are applied to the current release line (`26.x`). Older upstream builds are not
maintained here.

## Reporting a vulnerability

Please do not open a public issue for a security problem. Use GitHub's private vulnerability reporting:

https://github.com/INVSE/DNGProcessor26/security/advisories/new

Include:

- Affected version or commit.
- Android version and device model.
- A short description of the impact.
- Reproduction steps or a sample file, if it is safe to share.
- Whether the issue requires a malicious DNG file, a malicious document provider, or only normal use.

The app processes untrusted files and does not use the network. Reports about parser crashes, excessive
memory use, path handling, or exported components are in scope.

## Scope

- DNG/TIFF parsing and file handling.
- Android components, permissions, and exported services/receivers.
- Output path handling and MediaStore interaction.
- GPU/EGL resource handling.

General image-quality complaints and unsupported camera formats are normal bug reports, not security
issues.
