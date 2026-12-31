# Releasing

Release APKs are signed with one stable key, so a new version installs over the old one and keeps its settings and pairing. CI debug APKs use a throwaway key per run and don't.

## One-time setup
On a trusted computer with a JDK and a signed-in `gh`:

```sh
android/scripts/setup-signing-key.sh
```

It creates the key in `~/.config/airi-signing` and saves it as the repo secrets `AIRI_KEYSTORE_BASE64` and `AIRI_KEYSTORE_PASSWORD`. Back that folder up privately. If the key is lost, every install must be uninstalled before it can update. Never commit it.

## Publish
Tag a commit on `main`:

```sh
git tag v0.1.0-alpha.1 origin/main && git push origin v0.1.0-alpha.1
```

`release.yml` tests, builds, signs and publishes the APK. A tag with a suffix (`-alpha.1`) becomes a pre-release. The version name comes from the tag; the version code is the workflow's run number, so it always increases.
