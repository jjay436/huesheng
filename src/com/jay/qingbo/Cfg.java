package com.jay.qingbo;

/**
 * 寻址常量集中在这里：运行期才拼出来，源码与安装包里都不留明文主机名/IP。
 * 值都是编码后的字节串，解码规则见下面的 s()。
 */
final class Cfg {

    /** 每个字节按 (KEY + 偏移) 异或，避免同一条串在包里出现固定模式。 */
    private static final int KEY = 0x37;

    static String s(String b64) {
        byte[] d = android.util.Base64.decode(b64, android.util.Base64.NO_WRAP);
        for (int i = 0; i < d.length; i++) {
            d[i] = (byte) (d[i] ^ ((KEY + i) & 0xFF));
        }
        return new String(d, java.nio.charset.Charset.forName("UTF-8"));
    }

    static final String HOST_NAME = s("QE9OFFVfXEoMcG8hLCk=");
    static final String BASE_URL = s("X0xNSkgGEhFINzZsLSckMnR4ZykkIQ==");

    static final String[] NODES = {
            s("BgAMFAkNCxAOcXZscXBw"),
            s("BAEXCwsEEw8Jcm9wc3Q="),
            s("BAEXCwsEEw8Jcm9wc3U="),
            s("BAEXCwsEEw8Jcm9wc3Y="),
            s("BAEXCwsEEw8Jcm9wc3c="),
            s("BAEXCwsEEw8Jcm9wc3A="),
            s("BgAMFAkNCxAOcXdscXI="),
            s("BgAMFAkNCxAOcXdscnx0")
    };

    static final String[] RES_HOSTS = {
            s("QUpcSRVXS1Fbd28hLCk="),
            s("QUpcSRVXSUkPcHZsICso"),
            s("QUtLX0gSVkpIcHF1bScqKw==")
    };

    static final String[][] RES_NODES = {
            {s("BgoAFAkOChANc3Rse3A="), s("BgoAFAkOChANc3Rse3E="), s("AQ4XAwgSBQ8RcXNz"), s("AQ4XAwgSBQ8RcXNw")},
            {s("BQkIFAINEwYRdng="), s("BgoLFAoFDhANdXFsdnw="), s("BgkLFAMIEw8McW91eg==")},
            {s("BQkIFAINEwYRdng="), s("BgoLFAoFDhANdXFsdnw="), s("BgkLFAMIEw8McW91eg==")}
    };

    private Cfg() {
    }
}
