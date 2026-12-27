import java.io.*;
import java.util.*;
import java.util.zip.*;
import dev.fast.files.*;
public class ViewerTest{
 public static void main(String[] args)throws Exception{
  try(ZipFile zip=new ZipFile(args[0])){
   Workbook book=new Workbook(zip);
   assert book.getSheets().size()==2;
   assert book.getSheets().get(1).getName().equals("Notes");
   Table data=book.read(0);
   assert data.getWidth()==27;
   var row=data.getRows().get(0).getSecond();
   assert row.get(0).equals("Invoice");
   assert row.get(2).equals("2025-01-04") : row;
   assert row.get(3).equals("25%") : row;
   assert row.get(26).equals("=D1*4");
   assert book.read(1).getRows().get(0).getSecond().get(1).equals("Résumé");
   assert WorkbookKt.letters(26).equals("AA");
   assert WorkbookKt.readBounded(zip,"xl/workbook.xml",100000).length>0;
   try{WorkbookKt.readBounded(zip,"xl/workbook.xml",10);throw new AssertionError();}catch(IllegalArgumentException expected){}
  }
  for(String path:List.of("../leak","/root","dir/../../x","C:/name","a\\b"))assert !WorkbookKt.safeMember(path);
  assert WorkbookKt.safeMember("dir/file.txt");
  try(ZipFile zip=new ZipFile(args[1])){
   try{new Workbook(zip);throw new AssertionError();}catch(IllegalArgumentException expected){}
  }
  try(ZipFile zip=new ZipFile(args[2])){
   assert new Workbook(zip).read(0).getRows().get(0).getSecond().get(0).equals("Shared value");
  }
  System.out.println("Passed workbook, shared string, cell, path, XML and size limit checks");
 }
}
