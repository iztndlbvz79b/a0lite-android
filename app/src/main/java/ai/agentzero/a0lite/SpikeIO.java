package ai.agentzero.a0lite;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.charset.Charset;

final class SpikeIO {
    private SpikeIO() {}
    static byte[] readAll(InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int count;
        while ((count = in.read(buffer)) != -1) out.write(buffer, 0, count);
        return out.toByteArray();
    }
    static String readText(File file, Charset charset) throws Exception {
        try (FileInputStream in = new FileInputStream(file)) { return new String(readAll(in), charset); }
    }
    static void copy(InputStream in, ByteArrayOutputStream out) throws Exception {
        byte[] buffer = new byte[8192];
        int count;
        while ((count = in.read(buffer)) != -1) out.write(buffer, 0, count);
    }
}
