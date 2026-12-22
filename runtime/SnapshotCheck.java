package local.u39.containers;
import java.io.*;
import java.nio.file.*;
class SnapshotCheck {
 static void put(File f,int v)throws Exception { try(RandomAccessFile r=new RandomAccessFile(f,"rw")){r.seek(GuestFiles.SIZE-4);r.writeInt(v);} }
 static void check(File f,int v)throws Exception { try(RandomAccessFile r=new RandomAccessFile(f,"r")){r.seek(GuestFiles.SIZE-4);if(r.readInt()!=v) throw new AssertionError();} }
 public static void main(String[] a)throws Exception {
  File home=new File(a[0]).getCanonicalFile();GuestFiles g=new GuestFiles(home,home);File disk=new File(home,"data.img");if(disk.exists())throw new IOException();
  g.prepare(false,null); put(disk,17);g.snapshot();put(disk,31);put(g.snapshotFile(),42);
  try{g.restoreSnapshot();throw new AssertionError();}catch(IOException expected){}check(disk,31);if(g.undo().exists())throw new AssertionError();System.out.println("corrupt snapshot rejected, disk intact");
  put(g.snapshotFile(),17);g.restoreSnapshot();check(disk,17);check(g.undo(),31);
  try{g.restoreSnapshot();throw new AssertionError();}catch(IOException expected){}check(disk,17);check(g.undo(),31);
  System.out.println("2 GiB snapshot restore PASS, previous disk preserved");
 }
}
