package io.github.yudigaga.taplusbridge.recognition;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/** Deterministic text fixtures shared between the local test panel and the JVM suite. */
public final class SceneBench {
    public record Report(int total, int passed, int missing, int unexpected, long medianUs, long p95Us) {}
    private SceneBench() {}
    public static Report run() {
        long[] durations = new long[240];
        int i=0, pass=0, missed=0, extra=0;
        for (int n=0;n<24;n++) {
            String url="https://reader.example/post/"+n+"?id="+n+"%2Fb";
            String other="https://other.example/story/"+n;
            String magnet="magnet:?xt=urn:btih:"+String.format(Locale.ROOT,"%040x",n+1);
            String file="ed2k://|file|中文%20资料"+n+".zip|123|"+String.format(Locale.ROOT,"%032x",n+1)+"|/";
            String[] examples={"正文："+url+"。","回复 "+n+"\n"+url+"\u3000结束",
                "<a data-href='"+other+"' href='"+url+"'>阅读</a>",
                "<msg><appmsg><title>"+other+"</title><url>"+url+"</url></appmsg></msg>",
                url+"\n"+other+"\n"+url, file.replace("%20"," ")+ "、"+magnet,
                "标题 "+n+"…",url+"…","<card><title>"+other+"</title></card>",
                magnet.substring(0,40)+"\n"+magnet.substring(40)};
            List<List<String>> expected=List.of(List.of(url),List.of(url),List.of(url),List.of(url),
                    List.of(url,other),List.of(file,magnet),List.of(),List.of(),List.of(),List.of(magnet));
            for(int j=0;j<examples.length;j++){
                long began=System.nanoTime();
                List<String> actual=j==9 ? OcrLinks.extract(examples[j]) : LinkExtractor.extract(examples[j]);
                durations[i++]=(System.nanoTime()-began)/1000;
                var wanted=expected.get(j);
                if(actual.equals(wanted)) pass++;
                if(!actual.containsAll(wanted)) missed++;
                if(!wanted.containsAll(actual)) extra++;
            }
        }
        Arrays.sort(durations);
        return new Report(i,pass,missed,extra,durations[i/2],durations[(i*95-1)/100]);
    }
}
