# Exposure Check

A small Android app that checks whether **your own** camera or device is open to
the public internet, using Shodan's host-lookup API. It detects your public IP
(or you type one you own), looks it up on Shodan, and shows what the outside
world can see — open ports and services, with camera/video ports flagged.

It does **not** scan ranges or hunt other people's devices. Only check IPs and
networks you own or are authorised to test.

## GitHub secrets (3 total)

| Secret | What it is |
| --- | --- |
| `KEYSTORE_BASE64` | The release signing key, base64-encoded (one secret, one file). |
| `SHODAN_KEY_1` | Your main Shodan API key. |
| `SHODAN_KEY_2` | A second Shodan key (optional). The app falls back to it if the first is out of credits. |

### Setting them
```
gh secret set KEYSTORE_BASE64 < signing/release.jks.base64
gh secret set SHODAN_KEY_1 --body "your-first-key"
gh secret set SHODAN_KEY_2 --body "your-second-key"
```

The signing keystore password is `byso-expose-2026` (baked into `app/build.gradle.kts`).
Keep `signing/release.jks` safe — it's the only key that can sign updates.

## Build
Actions → **Build signed APK** → Run workflow. The signed APK is attached to the
`v1.0` release.
