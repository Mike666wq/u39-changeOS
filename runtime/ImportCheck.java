package local.u39.containers;
import java.io.*;
import java.nio.file.*;
import java.util.*;
public class ImportCheck {
 public static void main(String[] args) throws Exception {
  File dir = new File(args[0]).getAbsoluteFile(); GuestFiles f = new GuestFiles(dir,dir);
  Path yaml=Paths.get("双服务示例.yml"), tar=Paths.get("nginx-arm64.tar");
  try(InputStream in=Files.newInputStream(yaml)){ f.importYaml(in); }
  try(InputStream in=Files.newInputStream(tar)){ f.importImages(in); }
  byte[] project=Files.readAllBytes(f.project.toPath());
  if(project.length%512!=0 || !Arrays.equals(Arrays.copyOf(project,(int)Files.size(yaml)),Files.readAllBytes(yaml)))throw new IOException();
  for(byte[] b:new byte[][]{new byte[0],new byte[]{0},new byte[131073],new byte[]{(byte)0xff}}){
   try{f.importYaml(new ByteArrayInputStream(b));throw new AssertionError();}catch(IOException expected){}
  }
  try{f.importImages(new ByteArrayInputStream(new byte[1024]));throw new AssertionError();}catch(IOException expected){}
  if(!Arrays.equals(project,Files.readAllBytes(f.project.toPath()))||Files.mismatch(tar,f.images.toPath())!=-1)throw new AssertionError();
  List<String> cmd=f.prepare(false,null).command();
  if(!cmd.contains("ubd3r="+f.project)||!cmd.contains("ubd5r="+f.images)||!cmd.contains("u39_new=1")||f.prepare(false,null).command().contains("u39_new=1"))throw new AssertionError();
  System.out.println("PASS tar+yaml, invalid input rollback, launch args, fresh disk flag");
 }
}
