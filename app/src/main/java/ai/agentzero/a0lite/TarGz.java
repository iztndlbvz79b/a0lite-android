package ai.agentzero.a0lite;

import android.system.Os;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.zip.GZIPInputStream;

final class TarGz {
    private TarGz() {}
    static void extract(InputStream source, File root) throws Exception {
        File base = root.getCanonicalFile();
        byte[] h = new byte[512], buf = new byte[32768];
        InputStream tar = source;
        if (source.markSupported()) source.mark(2);
        int first = source.read(), second = source.read();
        if (source.markSupported()) source.reset();
        else throw new java.io.IOException("asset stream does not support probing");
        if (first == 0x1f && second == 0x8b) tar = new GZIPInputStream(source);
        try (InputStream in = tar) {
            while (true) {
                read(in, h, 0, 512);
                if (h[0] == 0) return;
                String name = field(h,0,100), prefix = field(h,345,155);
                if (!prefix.isEmpty()) name = prefix + "/" + name;
                long size = octal(h,124,12);
                int type = h[156];
                File f = new File(base,name).getCanonicalFile();
                if (!f.toPath().startsWith(base.toPath())) throw new SecurityException("tar path escaped root");
                if (type == '5') f.mkdirs();
                else if (type == 0 || type == '0') {
                    File parent=f.getParentFile(); if(parent!=null) parent.mkdirs();
                    try(FileOutputStream out=new FileOutputStream(f)) { long left=size; while(left>0){int n=in.read(buf,0,(int)Math.min(buf.length,left));if(n<0)throw new java.io.EOFException();out.write(buf,0,n);left-=n;} }
                    int mode=(int)octal(h,100,8);
                    if ((mode & 0111)!=0) try { Os.chmod(f.getAbsolutePath(), 0755); } catch (Throwable ignored) { f.setExecutable(true, false); }
                } else if (type == '2') {
                    String link=field(h,157,100);
                    File parent=f.getParentFile(); if(parent!=null)parent.mkdirs();
                    java.nio.file.Path linkPath=java.nio.file.Paths.get(link);
                    if (linkPath.isAbsolute()) linkPath=java.nio.file.Paths.get(link.substring(1));
                    java.nio.file.Path resolved=f.getParentFile().toPath().resolve(linkPath).normalize();
                    if (!resolved.startsWith(base.toPath())) throw new SecurityException("tar symlink escaped root");
                    try { Os.symlink(linkPath.toString(), f.getAbsolutePath()); }
                    catch (Throwable ignored) {}
                } else if (type == '1') {
                    String link=field(h,157,100);
                    File hardlinkSource=new File(base, link).getCanonicalFile();
                    if (!hardlinkSource.toPath().startsWith(base.toPath()) || !hardlinkSource.isFile()) throw new SecurityException("invalid tar hardlink");
                    File parent=f.getParentFile(); if(parent!=null) parent.mkdirs();
                    try (java.io.FileInputStream input=new java.io.FileInputStream(hardlinkSource); FileOutputStream output=new FileOutputStream(f)) { byte[] copy=new byte[32768]; int n; while((n=input.read(copy))!=-1) output.write(copy,0,n); }
                } else skip(in,size);
                skip(in,(512-size%512)%512);
            }
        }
    }
    private static void read(InputStream in,byte[] b,int o,int n)throws Exception {while(n>0){int r=in.read(b,o,n);if(r<0)throw new java.io.EOFException();o+=r;n-=r;}}
    private static String field(byte[] b,int o,int n){int i=0;while(i<n&&b[o+i]!=0)i++;return new String(b,o,i,java.nio.charset.StandardCharsets.UTF_8);}
    private static long octal(byte[] b,int o,int n){long v=0;for(int i=o;i<o+n&&b[i]!=0;i++)if(b[i]>='0'&&b[i]<='7')v=(v<<3)+(b[i]-'0');return v;}
    private static void skip(InputStream in,long n)throws Exception{while(n>0){long x=in.skip(n);if(x<=0){if(in.read()<0)throw new java.io.EOFException();x=1;}n-=x;}}
}
