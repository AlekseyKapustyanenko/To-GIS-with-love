// Собрать extension (.rve — один dex) из smali набора: java -cp revanced-cli-all.jar Smali2Dex.java <smali-dir> <out.rve>
import com.android.tools.smali.smali.Smali;
import com.android.tools.smali.smali.SmaliOptions;
import java.util.List;

public class Smali2Dex {
    public static void main(String[] a) throws Exception {
        SmaliOptions o = new SmaliOptions();
        o.outputDexFile = a[1];
        o.apiLevel = 26;
        if (!Smali.assemble(o, List.of(a[0]))) { System.err.println("smali: ошибка сборки"); System.exit(1); }
    }
}
