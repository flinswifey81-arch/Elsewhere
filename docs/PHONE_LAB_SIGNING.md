# Phone Lab — independent signing (historical)

This records the signed immersion branch handoff and its original workflow. For current Test procedures, follow the [CI and APK approval policy](CI_APK_APPROVAL_POLICY.md). The historical push, signing and rerun steps below are retained as recovery evidence only.

Phone Lab is a separate installable Android application. It has no dependency on Hazel's Test signer.

- Package: `com.aistudio.elsewhere.abwzy.test.lab.immersion`
- Launcher: **Elsewhere Phone Lab**
- Baseline local Music + launcher build: [run 46349782959](https://github.com/flinswifey81-arch/Elsewhere/actions/runs/46349782959), source `961c7e60079153d7e0700a6ae169bf2ceb3fff2c`. CI passed; the owner reported successful installation and playback.
- Initial manual signing attempt [46353302814](https://github.com/flinswifey81-arch/Elsewhere/actions/runs/46353302814) verified the unsigned input and stopped because the older Test keystore secret was not available. No signed Phone Lab APK was produced by that attempt.
- Since this is a first installation, use a new permanent **Phone Lab-only** key. Do not substitute the production or Test keys. If a Phone Lab APK has already been signed/installed separately, recover its original signer rather than creating a replacement.

## One-time owner setup on Windows

Use your own trusted computer, not a cloud runner. You need Java keytool (JDK 17/21 or Android Studio's bundled JBR), GitHub CLI, and a GitHub account authorized to configure this repository.

If GitHub CLI is not installed:

```powershell
winget install --id GitHub.cli -e
```

Open a fresh PowerShell window, sign in and download the setup script:

```powershell
gh auth login --hostname github.com
Invoke-WebRequest -Uri 'https://raw.githubusercontent.com/flinswifey81-arch/Elsewhere/work/persona-phone-immersion/qa/setup-phone-lab-signing.ps1' -OutFile "$env:TEMP\setup-phone-lab-signing.ps1"
notepad "$env:TEMP\setup-phone-lab-signing.ps1"
```

Review the downloaded script. Then run it:

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "$env:TEMP\setup-phone-lab-signing.ps1"
```

The execution-policy setting applies only to that child PowerShell process. Type CREATE for a first-time key, enter a strong password (at least 12 printable ASCII characters, no spaces), confirm it, and type CONFIGURE to authorize the encrypted GitHub secret upload. The script writes only the four dedicated Lab secrets and the Lab certificate pin. It keeps the key at `%USERPROFILE%\.elsewhere-signing\phone-lab.p12`, outside the repository, and refuses to replace a configured identity. Back up that key securely and save its password in your password manager. Never upload the key to a public artifact, GitHub commit, or chat. The owner successfully configured the dedicated signing key and installed signed Phone Lab builds. Do not repeat setup for ordinary updates.

The dedicated repository Actions secrets are:

- `ELSEWHERE_PHONE_LAB_KEYSTORE_BASE64`
- `ELSEWHERE_PHONE_LAB_STORE_PASSWORD`
- `ELSEWHERE_PHONE_LAB_KEY_ALIAS`
- `ELSEWHERE_PHONE_LAB_KEY_PASSWORD`

The repository Actions **variable** (public certificate fingerprint, not a private key) is `ELSEWHERE_PHONE_LAB_CERT_SHA256`. The signer requires this pin. Existing production and Test secrets and variables are not changed. If the script is interrupted, rerun it with the same local key and password; never delete the key to solve an error.

## Automatic signing (preferred)

The isolated preview workflow now signs its own successful push build on a fresh runner. The signing job has no checkout or source build, receives only the same run's verified unsigned artifact, validates the exact commit and version, and uses the existing dedicated key and pinned certificate. It runs only for this repository's Phone Lab branch after all preview steps pass. Download **Elsewhere-Phone-Lab-APK** from the successful preview run on the phone; no laptop or manual trigger is needed. Do not uninstall an existing Phone Lab installation. If signing fails, review the job and correct the failure; never regenerate a working key.

## Manual signing fallback

1. Open [Build Android Testing APK](https://github.com/flinswifey81-arch/Elsewhere/actions/workflows/build-testing-apk.yml).
2. Click **Run workflow** and choose **work/persona-phone-immersion** (not main).
3. Click **Run workflow** again. The run is named **Sign Elsewhere Phone Lab**.
4. After success, download the **Elsewhere-Phone-Lab-APK** artifact from the completed run, extract the ZIP, and install its **Elsewhere-Phone-Lab.apk**. Check the manifest and certificate records. Do not install an unsigned APK or uninstall an existing Elsewhere installation.
5. Keep the signed certificate fingerprint and permanent key unchanged for future Phone Lab updates.

The signer downloads an artifact from the successful Phone Lab-specific push workflow, verifies the source/manifest/checksum/version, aligns it, verifies the dedicated certificate pin, rejects the historical production certificate, signs it, verifies the signature and identity, and removes the temporary keystore. No Gradle source build runs with signing secrets. No production release is made. Signing-only changes to this workflow, this document and the setup helper can reuse the last successful app preview; other source changes must pass a fresh preview.

Unsigned artifacts expire after three days; rerun a successful preview if expired. Signed artifacts are retained for 14 days. The repository is public, so signed app artifacts may be accessible to authenticated users with repository read access; they do not contain your private RP data or signing secrets.

## Merge boundary

GitHub registers the manual workflow from the default branch. To avoid changing main, this branch replaces the existing `.github/workflows/build-testing-apk.yml` only here. Preserve the original Sandbox-signing workflow when integrating app features. Do not merge either branch-specific signing workflow to main or the consolidated Test branch.
