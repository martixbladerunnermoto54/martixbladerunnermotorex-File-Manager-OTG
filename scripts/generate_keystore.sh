#!/usr/bin/env sh
# BladeRunner OTG — Upload Keystore Generator & GitHub Secrets Helper
# Uses keyAlias="upload" to match app/build.gradle.kts signingConfigs.release.
# NEVER commit generated .jks / .keystore files or passwords to Git.

set -eu

KEYSTORE_OUT="${1:-my-upload-key.jks}"
KEY_ALIAS="upload"
VALIDITY_DAYS=10000

echo "=== BladeRunner OTG Upload Keystore Helper ==="

# 1. Verify .gitignore protects *.jks and *.keystore
if [ -f ".gitignore" ]; then
    if ! grep -Eq '^\*\.jks$' .gitignore || ! grep -Eq '^\*\.keystore$' .gitignore; then
        echo "WARNING: .gitignore should ignore '*.jks' and '*.keystore' before generating a keystore!"
        exit 1
    fi
    echo "[OK] .gitignore ignores *.jks and *.keystore."
fi

if [ -e "$KEYSTORE_OUT" ]; then
    echo "Keystore already exists at: $KEYSTORE_OUT"
    echo "Delete or pass a different output path if you intend to generate a new keystore."
    exit 1
fi

if ! command -v keytool >/dev/null 2>&1; then
    echo "ERROR: 'keytool' not found. Install JDK 17+ and ensure keytool is on PATH."
    exit 1
fi

echo "Generating RSA 4096-bit upload keystore at $KEYSTORE_OUT (alias: $KEY_ALIAS)..."
keytool -genkeypair \
    -v \
    -keystore "$KEYSTORE_OUT" \
    -storetype PKCS12 \
    -keyalg RSA \
    -keysize 4096 \
    -validity "$VALIDITY_DAYS" \
    -alias "$KEY_ALIAS"

echo ""
echo "=== Next Steps: Configure GitHub Repository Secrets ==="
echo "1. Encode your keystore to single-line Base64 (copy the output safely):"
echo "   Linux:  base64 -w 0 \"$KEYSTORE_OUT\""
echo "   macOS:  base64 -i \"$KEYSTORE_OUT\" | tr -d '\\n'"
echo ""
echo "2. In GitHub -> Settings -> Secrets and variables -> Actions -> New repository secret:"
echo "   - SIGNING_KEYSTORE_BASE64 : (paste the base64 output above)"
echo "   - KEYSTORE_PASSWORD       : (the keystore password you entered)"
echo "   - KEY_PASSWORD            : (the key password you entered)"
echo ""
echo "3. Keep a secure offline backup of \"$KEYSTORE_OUT\" and NEVER commit it to Git."
echo "4. Push a release tag to trigger signed APK + AAB + GitHub Release:"
echo "   git tag v0.7.1 && git push origin v0.7.1"
