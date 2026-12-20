package ai.agentzero.a0lite;

import android.system.Os;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.GZIPInputStream;

final class TarGz {
    static final class Stats { int files, dirs, links, skipped; final List<String> skippedTypes = new ArrayList<>(); final List<String> firstNames = new ArrayList<>(); }
    static Stats lastStats = new Stats();
    private TarGz() {}
    static Stats extract(InputStream source, File root) throws Exception {
        Stats stats = new Stats(); lastStats = stats; File base = root.getCanonicalFile(); byte[] h = new byte[512], buf = new byte[32768];
        source.mark(2); int a=source.read(), b=source.read(); source.reset(); InputStream tar=(a==0x1f&&b==0x8b)?new GZIPInputStream(source):source;
        try (InputStream in=tar) {
            String paxPath=null,paxLink=null,longName=null,longLink=null;
            while(true){ read(in,h,0,512); if(h[0]==0) break; int type=h[156]&255; long size=octal(h,124,12); String name=field(h,0,100), prefix=field(h,345,155), link=field(h,157,100);
                if(!prefix.isEmpty()) name=prefix+"/"+name; if(longName!=null){name=longName;longName=null;} if(longLink!=null){link=longLink;longLink=null;} if(paxPath!=null){name=paxPath;paxPath=null;} if(paxLink!=null){link=paxLink;paxLink=null;}
                if(stats.firstNames.size()<20) stats.firstNames.add(name);
                if(type=='L'||type=='K'){ String v=readText(in,size,buf); if(type=='L') longName=v; else longLink=v; pad(in,size); continue; }
                if(type=='x'||type=='g'){ String p=readText(in,size,buf); for(String row:p.split("\\n")){int sp=row.indexOf(' '), eq=row.indexOf('=',sp+1); if(sp>0&&eq>sp){String k=row.substring(sp+1,eq),v=row.substring(eq+1); if(v.endsWith("\n"))v=v.substring(0,v.length()-1); if(k.equals("path"))paxPath=v; if(k.equals("linkpath"))paxLink=v;}} pad(in,size); continue; }
                String clean=normalize(name); File f=new File(base,clean).getCanonicalFile(); if(!f.toPath().startsWith(base.toPath())) throw new SecurityException("tar path escaped root: "+name);
                if(type=='5'){ delete(f); f.mkdirs(); chmod(f,0700|(int)(octal(h,100,8)&0777)); stats.dirs++; skip(in,size); }
                else if(type==0||type=='0'){ delete(f); File p=f.getParentFile(); if(p!=null)p.mkdirs(); try(FileOutputStream out=new FileOutputStream(f)){copy(in,out,size,buf);} chmod(f,(int)(octal(h,100,8)&0777)); stats.files++; }
                else if(type=='2'){ delete(f); File p=f.getParentFile(); if(p!=null)p.mkdirs(); Os.symlink(link,f.getAbsolutePath()); stats.links++; skip(in,size); }
                else if(type=='1'){ delete(f); File target=new File(base,normalize(link)).getCanonicalFile(); if(!target.toPath().startsWith(base.toPath())||!target.exists()) throw new IOException("hardlink target missing: "+link); File p=f.getParentFile();if(p!=null)p.mkdirs(); try(FileInputStream src=new FileInputStream(target);FileOutputStream out=new FileOutputStream(f)){copy(src,out,target.length(),buf);} chmod(f,(int)(octal(h,100,8)&0777)); stats.files++; skip(in,size); }
                else { if(stats.skippedTypes.size()<10)stats.skippedTypes.add((char)type+" "+name); stats.skipped++; skip(in,size); }
                pad(in,size);
            }
        } return stats;
    }
    private static String normalize(String n){ n=n.replace('\\','/'); while(n.startsWith("./"))n=n.substring(2); if(n.startsWith("/")) n=n.substring(1); for(String p:n.split("/")) if(p.equals("..")) throw new SecurityException("tar traversal: "+n); return n; }
    private static void delete(File f){ if(f.exists()){if(f.isDirectory()&&!Files.isSymbolicLink(f.toPath())){File[] c=f.listFiles();if(c!=null)for(File x:c)delete(x);} f.delete();} }
    private static void chmod(File f,int mode){try{Os.chmod(f.getAbsolutePath(),mode);}catch(Throwable ignored){f.setExecutable((mode&0111)!=0,false);f.setWritable(true,false);}}
    private static void copy(InputStream in,OutputStream out,long n,byte[] b)throws IOException{while(n>0){int r=in.read(b,0,(int)Math.min(b.length,n));if(r<0)throw new EOFException();out.write(b,0,r);n-=r;}}
    private static String readText(InputStream in,long n,byte[] b)throws IOException{ByteArrayOutputStream o=new ByteArrayOutputStream();copy(in,o,n,b);return o.toString(StandardCharsets.UTF_8.name()).replace("\0","");}
    private static void read(InputStream in,byte[] b,int o,int n)throws IOException{while(n>0){int r=in.read(b,o,n);if(r<0)throw new EOFException();o+=r;n-=r;}}
    private static String field(byte[] b,int o,int n){int i=0;while(i<n&&b[o+i]!=0)i++;return new String(b,o,i,StandardCharsets.UTF_8);}
    private static long octal(byte[] b,int o,int n){long v=0;for(int i=o;i<o+n&&b[i]!=0;i++)if(b[i]>='0'&&b[i]<='7')v=(v<<3)+(b[i]-'0');return v;}
    private static void skip(InputStream in,long n)throws IOException{while(n>0){long x=in.skip(n);if(x<=0){if(in.read()<0)throw new EOFException();x=1;}n-=x;}}
    private static void pad(InputStream in,long n)throws IOException{skip(in,(512-(n%512))%512);}
}
