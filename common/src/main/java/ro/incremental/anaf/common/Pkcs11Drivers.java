/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package ro.incremental.anaf.common;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Where the smart card's PKCS#11 driver is on this computer. The .cfg files ANAF ships name Windows paths
 * (C:\WINDOWS\system32\eTPKCS11.dll...); on macOS and Linux, or when a driver was installed elsewhere, the configured
 * file does not exist. Then the usual places of the drivers sold in Romania (SafeNet / Thales eToken and IDPrime,
 * Gemalto Classic Client, Bit4id, Athena, Oberthur / IDEMIA, OpenSC) are searched, those matching the card's name
 * first, and every PKCS#11 library found in the usual library folders after them.
 */
public final class Pkcs11Drivers {

    private Pkcs11Drivers() {
    }

    /** The configured driver when it exists, then the drivers found on this computer, best match for the card first. */
    public static List<String> candidates(String configured, String card) {
        Set<String> out = new LinkedHashSet<>();
        if (configured != null && new File(configured).isFile()) out.add(configured);
        // declaratii-anaf: a card shared from another computer through p11-kit (P11_KIT_SERVER_ADDRESS, the socket
        // of "p11-kit server" carried here over SSH): its client module stands for the card's own driver
        if (System.getenv("P11_KIT_SERVER_ADDRESS") != null) {
            for (String c : new String[]{"/usr/local/lib/p11-kit-client.so", "/usr/lib/x86_64-linux-gnu/pkcs11/p11-kit-client.so",
                    "/usr/lib/aarch64-linux-gnu/pkcs11/p11-kit-client.so", "/usr/lib64/pkcs11/p11-kit-client.so",
                    "/opt/homebrew/lib/pkcs11/p11-kit-client.so", "/usr/local/lib/pkcs11/p11-kit-client.so"}) {
                if (new File(c).isFile()) out.add(c);
            }
        }
        String hint = (card == null ? "" : card).toLowerCase(Locale.ROOT) + " " + (configured == null ? "" : new File(configured.replace('\\', '/')).getName().toLowerCase(Locale.ROOT));
        List<String> known = known();
        // the card's own family first
        for (String k : known) if (matches(hint, k) && new File(k).isFile()) out.add(k);
        for (String k : known) if (new File(k).isFile()) out.add(k);
        for (String k : scan()) out.add(k);
        return new ArrayList<>(out);
    }

    private static boolean matches(String hint, String path) {
        String p = path.toLowerCase(Locale.ROOT);
        if (hint.contains("safenet") || hint.contains("aladdin") || hint.contains("etoken") || hint.contains("etpkcs11") || hint.contains("dkck")) {
            return p.contains("etoken") || p.contains("etpkcs11") || p.contains("idprime");
        }
        if (hint.contains("gemalto") || hint.contains("gclib") || hint.contains("idprime")) {
            return p.contains("idprime") || p.contains("classicclient") || p.contains("gclib");
        }
        if (hint.contains("athena") || hint.contains("asepkcs")) return p.contains("asepkcs");
        if (hint.contains("oberthur") || hint.contains("ocscryptoki") || hint.contains("idemia")) return p.contains("ocscryptoki") || p.contains("idop11") || p.contains("awp");
        if (hint.contains("bit4id") || hint.contains("bit4")) return p.contains("bit4");
        if (hint.contains("epass")) return p.contains("ngp11") || p.contains("castle") || p.contains("epass");
        return false;
    }

    private static List<String> known() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        List<String> k = new ArrayList<>();
        if (os.contains("win")) {
            String sys = System.getenv("SystemRoot") == null ? "C:\\Windows" : System.getenv("SystemRoot");
            String pf = System.getenv("ProgramFiles") == null ? "C:\\Program Files" : System.getenv("ProgramFiles");
            String pf86 = System.getenv("ProgramFiles(x86)") == null ? "C:\\Program Files (x86)" : System.getenv("ProgramFiles(x86)");
            for (String dll : new String[]{"eTPKCS11.dll", "IDPrimePKCS11.dll", "bit4ipki.dll", "asepkcs.dll", "aetpkss1.dll", "ngp11v211.dll", "opensc-pkcs11.dll", "dkck201.dll"}) {
                k.add(sys + "\\System32\\" + dll);
            }
            k.add(pf + "\\Gemalto\\Classic Client\\BIN\\gclib.dll");
            k.add(pf + "\\Gemalto\\IDGo 800 PKCS#11\\IDPrimePKCS1164.dll");
            k.add(pf + "\\Oberthur Technologies\\AuthentIC Webpack\\DLLs\\OCSCryptoki.dll");
            k.add(pf + "\\OpenSC Project\\OpenSC\\pkcs11\\opensc-pkcs11.dll");
            k.add(pf86 + "\\Gemalto\\Classic Client\\BIN\\gclib.dll");
        } else if (os.contains("mac")) {
            for (String d : new String[]{"/usr/local/lib/", "/usr/local/lib/pkcs11/"}) {
                for (String f : new String[]{"libeTPkcs11.dylib", "libIDPrimePKCS11.dylib", "libClassicClientPKCS11.dylib", "libbit4ipki.dylib", "libaetpkss.dylib", "libASEP11.dylib", "opensc-pkcs11.so"}) k.add(d + f);
            }
            k.add("/Library/Frameworks/eToken.framework/Versions/Current/libeToken.dylib");
            k.add("/Library/Frameworks/eToken.framework/Versions/Current/libIDPrimePKCS11.dylib");
            k.add("/Library/bit4id/pkcs11/libbit4ipki.dylib");
            k.add("/Library/OpenSC/lib/opensc-pkcs11.so");
            k.add("/opt/homebrew/lib/opensc-pkcs11.so");
        } else {
            for (String d : new String[]{"/usr/lib/", "/usr/lib64/", "/usr/local/lib/", "/usr/lib/pkcs11/", "/usr/lib/x86_64-linux-gnu/", "/usr/lib/aarch64-linux-gnu/",
                    "/usr/lib/x86_64-linux-gnu/pkcs11/", "/usr/lib/aarch64-linux-gnu/pkcs11/"}) {
                for (String f : new String[]{"libeTPkcs11.so", "libIDPrimePKCS11.so", "libClassicClientPKCS11.so", "libbit4ipki.so", "libaetpkss.so", "libASEP11.so", "opensc-pkcs11.so"}) k.add(d + f);
            }
        }
        return k;
    }

    /** PKCS#11 libraries in the usual library folders, by their names. */
    private static List<String> scan() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String[] dirs = os.contains("win") ? new String[]{(System.getenv("SystemRoot") == null ? "C:\\Windows" : System.getenv("SystemRoot")) + "\\System32"}
                : os.contains("mac") ? new String[]{"/usr/local/lib", "/usr/local/lib/pkcs11", "/opt/homebrew/lib", "/Library/Frameworks/eToken.framework/Versions/Current"}
                : new String[]{"/usr/lib", "/usr/lib64", "/usr/local/lib", "/usr/lib/pkcs11", "/usr/lib/x86_64-linux-gnu", "/usr/lib/aarch64-linux-gnu",
                "/usr/lib/x86_64-linux-gnu/pkcs11", "/usr/lib/aarch64-linux-gnu/pkcs11"};
        List<String> out = new ArrayList<>();
        for (String d : dirs) {
            File[] files = new File(d).listFiles((dir, n) -> {
                String l = n.toLowerCase(Locale.ROOT);
                boolean lib = l.endsWith(".dll") || l.endsWith(".dylib") || l.endsWith(".so");
                return lib && (l.contains("pkcs11") || l.contains("pkcs") && l.contains("11") || l.contains("cryptoki") || l.contains("etoken") || l.contains("bit4ipki"));
            });
            if (files != null) for (File f : files) if (f.isFile()) out.add(f.getAbsolutePath());
        }
        return out;
    }
}
