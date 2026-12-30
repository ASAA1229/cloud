package com.asaa.cloud.provisioning.oci;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Base64;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class OciSettingsTest {

    private static final String ORG = UUID.randomUUID().toString();

    /** enabled, region, tenancy, user, fingerprint, key, key file, compartment, organizations, domain, shape, instances, ocpus, memory, disk. */
    private static String[] valid() {
        return new String[] {"true", "ap-hyderabad-1", FakeOci.TENANCY, FakeOci.USER, FakeOci.FINGERPRINT, FakeOci.pem(), "",
            FakeOci.COMPARTMENT, ORG, "", "", "", "", "", ""};
    }

    private static OciSettings with(int index, String value) {
        String[] v = valid();
        v[index] = value;
        return settings(v);
    }

    private static OciSettings settings(String[] v) {
        return new OciSettings(v[0], v[1], v[2], v[3], v[4], v[5], v[6], v[7], v[8], v[9], v[10], v[11], v[12], v[13], v[14]);
    }

    @Test
    void offByDefaultAndSaysHowToConnect() {
        String[] empty = new String[15];
        Arrays.fill(empty, "");
        OciSettings off = settings(empty);
        assertThat(off.usable()).isFalse();
        assertThat(off.setupHint()).contains("ASAA_OCI_ENABLED").contains("docs/ORACLE-PROVIDER.md");
        assertThat(new OciProvider(off).available()).isFalse();
        // Complete settings without the switch stay off.
        assertThat(with(0, "").usable()).isFalse();
        assertThat(with(0, "").privateKey).isNull();
    }

    @Test
    void completeSettingsAreUsableWithFreeLimits() {
        OciSettings s = settings(valid());
        assertThat(s.problems()).isEmpty();
        assertThat(s.usable()).isTrue();
        assertThat(s.maxInstances).isEqualTo(1);
        assertThat(s.maxOcpus).isEqualTo(2);
        assertThat(s.maxMemoryGb).isEqualTo(12);
        assertThat(s.maxBootDiskGb).isEqualTo(50);
        assertThat(s.shape.shape).isEqualTo("VM.Standard.A1.Flex");
    }

    @Test
    void everyMissingSettingIsNamed() {
        String[] only = new String[15];
        Arrays.fill(only, "");
        only[0] = "true";
        assertThat(settings(only).setupHint()).contains("ASAA_OCI_REGION", "ASAA_OCI_TENANCY_ID", "ASAA_OCI_USER_ID",
            "ASAA_OCI_KEY_FINGERPRINT", "ASAA_OCI_PRIVATE_KEY", "ASAA_OCI_COMPARTMENT_ID", "ASAA_OCI_ALLOWED_ORGANIZATIONS");
    }

    @Test
    void theTenancyRootIsRefusedAsCompartment() {
        assertThat(with(7, FakeOci.TENANCY).problems()).singleElement().asString().contains("tenancy root");
        assertThat(with(7, "ocid1.tenancy.oc1..other").usable()).isFalse();
    }

    @Test
    void limitsCannotGoBeyondAlwaysFree() {
        assertThat(with(10, "VM.Standard.E4.Flex").problems()).singleElement().asString().contains("Always Free shape");
        assertThat(with(11, "3").usable()).isFalse();
        assertThat(with(12, "3").problems()).singleElement().asString().contains("ASAA_OCI_MAX_OCPUS").contains("1 to 2");
        assertThat(with(13, "24").usable()).isFalse();
        assertThat(with(14, "200").usable()).isFalse();
        assertThat(with(12, "many").usable()).isFalse();
        OciSettings micro = with(10, "VM.Standard.E2.1.Micro");
        assertThat(micro.usable()).isTrue();
        assertThat(micro.maxMemoryGb).isEqualTo(2);
    }

    @Test
    void wrongValuesAreNamedButNeverRepeated(@TempDir Path dir) throws Exception {
        assertThat(with(5, "SECRET-VALUE").problems()).singleElement().asString()
            .contains("ASAA_OCI_PRIVATE_KEY").doesNotContain("SECRET-VALUE");
        assertThat(with(1, "http://evil").setupHint()).contains("ASAA_OCI_REGION").doesNotContain("evil");
        String[] file = valid();
        file[5] = "";
        file[6] = dir.resolve("missing-secret.pem").toString();
        assertThat(settings(file).problems()).singleElement().asString().contains("ASAA_OCI_PRIVATE_KEY_FILE").doesNotContain("missing-secret");
        Files.writeString(Path.of(file[6]), FakeOci.pem());
        assertThat(settings(file).usable()).isTrue();
    }

    @Test
    void readsBothPemFormsAndEscapedLineBreaks() {
        assertThat(PemKeys.rsaPrivateKey(FakeOci.pem().replace("\n", "\\n"))).isEqualTo(FakeOci.KEYS.getPrivate());
        assertThat(PemKeys.rsaPrivateKey(FakeOci.pem() + "OCI_API_KEY\n")).isEqualTo(FakeOci.KEYS.getPrivate());
        // PKCS#1 is the content of the PKCS#8 octet string, which starts after a fixed 26-byte header for 2048-bit keys.
        byte[] pkcs8 = FakeOci.KEYS.getPrivate().getEncoded();
        String pkcs1 = Base64.getMimeEncoder().encodeToString(Arrays.copyOfRange(pkcs8, 26, pkcs8.length));
        String head = "-----BEGIN RSA PRIVATE KEY-----\n";
        String tail = "\n-----END RSA PRIVATE KEY-----";
        assertThat(PemKeys.rsaPrivateKey(head + pkcs1 + tail)).isEqualTo(FakeOci.KEYS.getPrivate());
        assertThatThrownBy(() -> PemKeys.rsaPrivateKey(head + "Proc-Type: 4,ENCRYPTED\n\n" + pkcs1 + tail)).isInstanceOf(IllegalArgumentException.class);
    }
}
