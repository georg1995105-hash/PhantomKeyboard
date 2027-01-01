package pro.veor.phantom.keyboard;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Final-only decision on the existing model's selected lexical token log-probabilities.
 * This is a fixed, independently checked rejection rule, not a calibrated probability of correctness.
 * Do not use it to change words, suppress multiword utterances, or infer language. */
final class SingleFinalConfidence {
    static final String OPTION = "phantom.qa25.lexical_log_probs.v1";
    private static final String PREFIX = "qa25-probs-v1:";
    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}]+");
    private static final double LOG_THRESHOLD = Math.log(.45);
    private static final int MAX_TOKENS = 4096;

    static boolean applies(String text) {
        if (text == null) return false;
        Matcher words=WORD.matcher(text);
        return words.find() && !words.find();
    }

    /** Throws on incompatible/missing score transport. A candidate may never silently
     * claim it used confidence when the exact expected native result was unavailable. */
    static boolean uncertain(String text, String[] tokens, String wire) {
        if (!applies(text)) return false;
        if (tokens==null || tokens.length==0 || tokens.length>MAX_TOKENS ||
                wire==null || !wire.startsWith(PREFIX) || wire.length()>MAX_TOKENS*32+PREFIX.length())
            throw new IllegalStateException("Missing exact final token scores");
        String[] parts=wire.substring(PREFIX.length()).split(",",-1);
        if(parts.length!=tokens.length) throw new IllegalStateException("Final token/score count mismatch");
        double all=0d, lexical=0d; int n=0;
        for (int i=0;i<tokens.length;i++) {
            double lp;
            try { lp=Double.parseDouble(parts[i]); }
            catch(NumberFormatException e) { throw new IllegalStateException("Malformed final token score",e); }
            if(Double.isNaN(lp)||Double.isInfinite(lp)||lp>.00001)
                throw new IllegalStateException("Invalid final token score");
            all+=lp;
            // Punctuation-only tokens are excluded, exactly as in the paired RNNT trial.
            if(tokens[i]!=null && WORD.matcher(tokens[i]).find()) { lexical+=lp; n++; }
        }
        double mean=n==0 ? all/tokens.length : lexical/n;
        return mean<LOG_THRESHOLD;
    }
}
