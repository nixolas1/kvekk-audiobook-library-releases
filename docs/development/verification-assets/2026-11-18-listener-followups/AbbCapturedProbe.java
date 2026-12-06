import app.mybooks.sources.*;
import java.lang.reflect.*;
import java.nio.file.*;
import java.util.*;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
/** Constructed metadata stress cases, NOT captured provider listings. No network or audio. */
public class AbbCapturedProbe {
 static CatalogBook book(String source,String title,String author,String series) throws Exception {
  Constructor<?> c=Arrays.stream(CatalogBook.class.getConstructors()).filter(x->x.getParameterCount()==29).findFirst().orElseThrow();
  Object[] p=new Object[29]; p[0]=source;p[1]=title;p[2]=title;p[3]=author;p[4]="";p[6]=series;p[9]=List.of();p[10]=0L;p[11]=0L;p[28]=List.of();
  return (CatalogBook)c.newInstance(p);
 }
 public static void main(String[] args)throws Exception {
 CatalogRules r=new CatalogRules();
 CatalogBook seed=book("audible",args[0],args[1],args[2].isEmpty()?null:args[2]);
 if(args.length==3) System.out.println(r.detailSearchTitle(seed));
 else if(args.length==4) System.out.println(java.util.Objects.toString(app.mybooks.sources.DetailOfferMatchingKt.detailAbbAlternateQuery(seed), ""));
 else System.out.println(r.sameDetailWork(seed,book("audiobookbay",args[3],args[4],null)));
 }
}
