## Summary

<!-- What does this change and why? -->

## Affected area

- [ ] App / UI / resources
- [ ] Kernel / initialization / swap / network / security boundary (requires owner review)
- [ ] GPU host / patches / third_party snapshots
- [ ] Guest component
- [ ] Build scripts / dependencies / license notices
- [ ] Documentation only

## Verification

- [ ] Host tests run (list below)
- [ ] Static/source check only (no device claim)
- [ ] Device test performed (device/Android/GPU details below; redact serials)

## Safety / licensing checklist

- [ ] No keystore, password, token, local path, serial, private log or Apple firmware added
- [ ] `app/standalone.properties` still contains placeholders only
- [ ] No APK or automatic publish/release workflow added
- [ ] Upstream copyright/license/trademark notices preserved
- [ ] GPU patch/source mapping stays in sync (`SOURCE-MAPPING.md`)