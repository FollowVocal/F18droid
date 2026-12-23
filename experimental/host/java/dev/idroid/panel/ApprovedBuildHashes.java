// SPDX-License-Identifier: GPL-3.0-or-later
// Generated values are replaced by scripts/build-r117-1-4c-host.sh before
// compiling the Host APK. Do not put a private key or real owner token here.
package dev.idroid.panel;

final class ApprovedBuildHashes {
    private ApprovedBuildHashes() { }

    // Production kernel from R117.1.2.4 / 1213 baseline; must remain byte-identical.
    static final String PRODUCTION_KERNEL_SHA256 =
            "744c82ebc5fcab058f051c8af8e76c733afd8458d8b9c639a4f49849ffa6d54b";

    // Replaced by the R117.1.4C kernel build script.
    static final String EXPERIMENTAL_KERNEL_SHA256 =
            "07d3e55b4e2509dd4fa20e4e592240e7c563b8ed2163f76186d57f7450722ee2";

    // Deprecated compatibility field. R117.1.4E no longer trusts a manifest by
    // comparing its own hash with a value embedded in the APK: that created a
    // circular dependency. External manifests are authenticated by Ed25519 over
    // their canonical payload (see ExperimentalDeploymentManifest).
    static final String APPROVED_MANIFEST_SHA256 = "";

    // Preview signing certificate SHA-256 (same certificate as 1213/1214/1215).
    static final String PREVIEW_CERT_SHA256 =
            "f1fea0f5c805ebe27a3e6c9d4a3cf649a0707fd15e1b05cd2142ee2389fe5b8f";

    static final int VERSION_CODE = 1220;
    static final String VERSION_NAME = "r117.1.4G-exp22g100-test";
    static final String PACKAGE_NAME = "org.f18droid.panel.preview";

    // Real owner key must be provisioned at deployment review; no real token or
    // owner private key exists in this build. Unit tests pass a test key API-side.
    static final boolean OWNER_KEY_CONFIGURED = false;
    static final String OWNER_PUBLIC_KEY_HEX = "";

    // R117.1.4E Stage 1: immutable trust configuration embedded in the Host APK.
    // These values are compile-time constants, never derived from a mutable file.
    static final String TARGET_MACHINE = "iPhone14,7";
    static final String TARGET_OS_BUILD = "22G100";
    static final String TARGET_DARWIN = "24.6.0";
    // R117.1.4G limited device regression-isolation build: a dedicated TEST key is
    // embedded only for this 1220 validation APK. It is NOT the owner key.
    static final boolean TEST_KEY_BUILD = true;
    static final String TEST_DEPLOYMENT_PUBLIC_KEY_HEX =
            "dfb255da6cba0bea5c546830961409d441d4691b3fb5cb86b413fe88eab045c6";
    static final String AUTHORIZATION_PUBLIC_KEY_HEX = "";
    static final boolean PRODUCTION_H4_GATE = false;
    static final boolean EXPERIMENTAL_H4_DEFAULT = false;
}