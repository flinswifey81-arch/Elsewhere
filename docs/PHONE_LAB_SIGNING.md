# Phone Lab — independent manual signing

The Phone Lab installation is separate from production and the consolidated Test app.

- Package: `com.aistudio.elsewhere.abwzy.test.lab.immersion`
- Launcher: **Elsewhere Phone Lab**
- Owner-only action: sign a successful preview using the existing permanent Test keystore, if available. No production key, throwaway CI debug key, source rebuild with signing secrets, or merge is involved.
- Baseline local Music + launcher build: [run 46349782959](https://github.com/flinswifey81-arch/Elsewhere/actions/runs/46349782959), source `961c7e60079153d7e0700a6ae169bf2ceb3fff2c`. The build passed CI and produced an unsigned input; device tests have not yet been performed.

## Sign on GitHub

1. Visit [Build Android Testing APK](https://github.com/flinswifey81-arch/Elsewhere/actions/workflows/build-testing-apk.yml).
2. Click **Run workflow**, then choose the branch **work/persona-phone-immersion** (not main).
3. Click the green **Run workflow** button. This branch's run is named **Sign Elsewhere Phone Lab**.
4. Once it succeeds, download **Elsewhere-Phone-Lab-APK** from the completed run's Artifacts section. Extract the ZIP. Install the included **Elsewhere-Phone-Lab.apk** on your device, after verifying its package and signer records. Do not uninstall your regular Elsewhere or Test app. Do not install the UNSIGNED preview input.
5. Keep the first successful SIGNER-SHA256 privately in your records. Future Phone Lab updates must keep that signer and an acceptable version code. Optional repository variable `ELSEWHERE_TEST_CERT_SHA256` pins the expected non-secret Test fingerprint; if a different lab signer has already been installed, compare the actual installed certificate before updating.

The selected preview must have passed the Phone Lab-specific push workflow on this repository and branch. The signer rejects stale source unless the only intervening changes are this manual workflow and this document. It confirms the unsigned APK's manifest, label, version, source commit and SHA-256 against the successful run, aligns it, uses the Test certificate, rejects the historical production certificate, and verifies the signed APK again. Signing secrets are scoped to the sign step, the temporary keystore is deleted, and the artifact contains only the APK and verification records. No app build runs with the signing secrets.

## If GitHub cannot sign

This workflow uses the existing repository Test secret names: `ELSEWHERE_TEST_KEYSTORE_BASE64`, `ELSEWHERE_TEST_STORE_PASSWORD`, `ELSEWHERE_TEST_KEY_ALIAS`, `ELSEWHERE_TEST_KEY_PASSWORD`. Their existence has not been independently confirmed. If any is absent, the workflow stops before signing. The owner can configure the existing permanent Test keystore under repository Settings → Secrets and variables → Actions, or use an owner-controlled local signing procedure with Android build-tools 36.0.0. Never send keys/passwords in chat, commit them, use production credentials, or use a fresh debug key each build.

Unsigned preview artifacts expire after three days; rerun the successful preview to obtain a fresh one if necessary. Signed artifacts are retained for 14 days. This is a public repository: GitHub artifacts can be accessible to other authenticated users with repository read access. The artifact does not contain signing secrets or your personal story data. Do not upload personal backups.

## Merge boundary

GitHub registers manual workflows from the default branch. To avoid editing main, this branch deliberately replaces the already-registered `.github/workflows/build-testing-apk.yml` only here. **Do not merge this replacement into main or the consolidated Test branch.** Preserve their original Sandbox-signing workflow when integrating application features. The Phone Lab signing operation itself never modifies another branch, signs production, or installs an APK.
