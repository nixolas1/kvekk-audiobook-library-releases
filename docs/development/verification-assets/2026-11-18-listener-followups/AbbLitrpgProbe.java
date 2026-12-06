import app.mybooks.sources.*;
import java.lang.reflect.*;
import java.nio.file.*;
import java.util.*;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
/** Constructed metadata stress cases, NOT captured provider listings. No network or audio. */
public class AbbLitrpgProbe {
 static CatalogBook book(String source,String title,String author,String series) throws Exception {
  Constructor<?> c=Arrays.stream(CatalogBook.class.getConstructors()).filter(x->x.getParameterCount()==29).findFirst().orElseThrow();
  Object[] p=new Object[29]; p[0]=source;p[1]=title;p[2]=title;p[3]=author;p[4]="";p[6]=series;p[9]=List.of();p[10]=0L;p[11]=0L;p[28]=List.of();
  return (CatalogBook)c.newInstance(p);
 }
 public static void main(String[] args)throws Exception {
  CatalogRules r=new CatalogRules();
  System.out.println("series\tvolume\tseed_title\tauthor\tconstructed_ABB_title\tquery\turl\taccepted\twrong_volume_rejected\twrong_author_rejected\tbundle_rejected");
  for(String row:Files.readAllLines(Path.of(args[0]))) {
   if(row.startsWith("#")||row.isBlank())continue;
   String[] x=row.split("\\t");String series=x[0],author=x[1];
   for(int n:new int[]{1,2}) {
    String title=x[n+1];String seedTitle=title+": A LitRPG Adventure";
    CatalogBook seed=book("audible",seedTitle,author,series+" #"+n);
    String alternate=series+" Book "+n+" - "+title;
    String query=r.detailSearchTitle(seed);
    boolean ok=r.sameDetailWork(seed,book("audiobookbay",alternate,author,null));
    boolean wrongVol=!r.sameDetailWork(seed,book("audiobookbay",series+" Book "+(n+1)+" - "+title,author,null));
    boolean wrongAuthor=!r.sameDetailWork(seed,book("audiobookbay",alternate,"Unrelated Writer",null));
    boolean bundle=!r.sameDetailWork(seed,book("audiobookbay",series+" Books 1-3 - "+title,author,null));
    System.out.println(String.join("\t",series,""+n,seedTitle,author,alternate,query,"https://audiobookbay.lu/?s="+URLEncoder.encode(query.toLowerCase(Locale.ROOT),StandardCharsets.UTF_8),""+ok,""+wrongVol,""+wrongAuthor,""+bundle));
   }
  }
 }
}
