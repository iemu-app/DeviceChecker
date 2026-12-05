// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.checks;

import android.content.Context;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.SystemClock;
import android.view.textservice.SentenceSuggestionsInfo;
import android.view.textservice.SpellCheckerInfo;
import android.view.textservice.SpellCheckerSession;
import android.view.textservice.SuggestionsInfo;
import android.view.textservice.TextInfo;
import android.view.textservice.TextServicesManager;

import app.iemu.idroid.devicechecker.R;
import app.iemu.idroid.devicechecker.core.Check;
import app.iemu.idroid.devicechecker.core.Kind;
import app.iemu.idroid.devicechecker.core.Reporter;
import app.iemu.idroid.devicechecker.core.Result;
import app.iemu.idroid.devicechecker.core.Section;
import app.iemu.idroid.devicechecker.util.Fmt;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Android's spell checker is the device's: iDroid's only SpellCheckerService
 * asks iOS's UITextChecker over the host link, and while the host does not
 * answer, every word passes. An English sentence with three typos must come
 * back with those words flagged and corrections suggested; it is asked twice,
 * so the report has the first answer's time and a warm one's. The person's own
 * language and Traditional Chinese are asked too, for the report only.
 */
public final class SpellCheckerCheck extends Check {
    static final String TEXT = "Helo wrld, this is a tset.";
    /** Each typo in TEXT and the correction the device is expected to suggest for it. */
    private static final String[][] TYPOS = {{"Helo", "Hello"}, {"wrld", "world"}, {"tset", "test"}};
    private static final String CHINESE = "這是一個測試，沒有錯字。";
    private static final int SUGGESTIONS = 5;
    /** The service waits 2 s for the host; binding it comes first. */
    private static final long ANSWER_TIMEOUT_MS = 6000;
    private static final Executor DIRECT = new Executor() {
        @Override
        public void execute(Runnable command) {
            command.run();
        }
    };

    public SpellCheckerCheck() {
        super("spell_checker", Section.IOS, R.string.check_spell_checker, R.string.check_spell_checker_desc,
                Kind.AUTOMATIC);
    }

    /** A word the spell checker flagged as a typo, with its suggestions. */
    private static final class Flag {
        final String word;
        final List<String> suggestions;

        Flag(String word, List<String> suggestions) {
            this.word = word;
            this.suggestions = suggestions;
        }

        @Override
        public String toString() {
            return word + (suggestions.isEmpty() ? " (no suggestion)" : " → " + String.join(", ", suggestions));
        }
    }

    /** The answers to one locale's session. */
    private static final class Answers {
        /** Why there is no answer: no session, or no reply in time; null when answered. */
        String error;
        boolean session;
        String checker = "none";
        /** -1 while that question has no answer. */
        long firstMs = -1;
        long warmMs = -1;
        List<Flag> first;
        List<Flag> warm;

        /** The answer that flagged more, the warm one on a tie. */
        List<Flag> best() {
            if (first == null) return warm;
            if (warm == null) return first;
            return first.size() > warm.size() ? first : warm;
        }
    }

    @Override
    public Result run(Context context, Reporter reporter, CancellationSignal signal) throws Exception {
        Result.Builder b = Result.builder();
        if (Build.VERSION.SDK_INT < 31) return b.skip("Needs Android 12 or later");
        reporter.progress(context.getString(R.string.spell_progress));
        TextServicesManager services = context.getSystemService(TextServicesManager.class);
        if (services == null) return b.fail("Android has no text services manager");
        b.metric("spell_checker_enabled", services.isSpellCheckerEnabled());
        SpellCheckerInfo current = services.getCurrentSpellCheckerInfo();
        b.metric("spell_checker", current == null ? "none" : current.getComponent().flattenToShortString());
        StringBuilder enabled = new StringBuilder();
        List<SpellCheckerInfo> infos = services.getEnabledSpellCheckerInfos();
        if (infos != null) {
            for (SpellCheckerInfo info : infos) {
                enabled.append(enabled.length() == 0 ? "" : ", ").append(info.getComponent().flattenToShortString());
            }
        }
        b.metric("enabled_spell_checkers", enabled.length() == 0 ? "none" : enabled.toString());
        if (current != null) {
            StringBuilder languages = new StringBuilder();
            for (int i = 0; i < current.getSubtypeCount(); i++) {
                languages.append(i == 0 ? "" : " ").append(current.getSubtypeAt(i).getLanguageTag());
            }
            b.metric("spell_checker_languages", languages.length() == 0 ? "none" : languages.toString());
        }

        Answers english = ask(services, Locale.US, TEXT);
        b.metric("session_spell_checker", english.checker);
        b.line("Text: " + Fmt.quote(TEXT));
        b.line("en-US: " + describe(english));

        // The person's language and Traditional Chinese, for the report only.
        Locale mine = context.getResources().getConfiguration().getLocales().get(0);
        List<Locale> others = new ArrayList<>();
        if (!same(mine, Locale.US)) others.add(mine);
        Locale chinese = Locale.forLanguageTag("zh-TW");
        if (!same(mine, chinese)) others.add(chinese);
        List<String> answered = new ArrayList<>();
        if (english.error == null) answered.add("en-US");
        for (Locale locale : others) {
            Answers other = ask(services, locale, "zh".equals(locale.getLanguage()) ? CHINESE : TEXT);
            String tag = locale.toLanguageTag();
            b.line(tag + ": " + describe(other));
            if (other.error == null) answered.add(tag);
        }
        b.metric("languages_answered", answered.isEmpty() ? "none" : String.join(", ", answered));

        if (english.error != null) {
            b.key(english.session ? "no answer" : "no session");
            if (current == null) return b.fail("Android has no spell checker");
            return b.fail("en-US: " + english.error + " (spell checker " + english.checker + ")");
        }
        b.metric("first_answer_ms", english.firstMs).metric("answer_ms", english.warmMs);
        List<Flag> flags = english.best();
        int typos = 0;
        int suggested = 0;
        int corrected = 0;
        List<String> wrong = new ArrayList<>();
        for (Flag flag : flags) {
            String[] typo = null;
            for (String[] candidate : TYPOS) if (candidate[0].equals(flag.word)) typo = candidate;
            if (typo == null) {
                wrong.add(flag.word);
                continue;
            }
            typos++;
            if (!flag.suggestions.isEmpty()) suggested++;
            for (String suggestion : flag.suggestions) {
                if (suggestion.equalsIgnoreCase(typo[1])) {
                    corrected++;
                    break;
                }
            }
        }
        b.metric("typos_flagged", typos + "/" + TYPOS.length).metric("typos_with_suggestions", suggested)
                .metric("expected_corrections", corrected + "/" + TYPOS.length)
                .metric("correct_words_flagged", wrong.isEmpty() ? "none" : String.join(", ", wrong));
        if (english.first != null && english.warm != null && english.first.size() != english.warm.size()) {
            b.line("The first answer flagged %d words, the second %d.", english.first.size(), english.warm.size());
        }
        b.key(typos + "/" + TYPOS.length + " flagged · " + english.warmMs + " ms");
        if (typos == 0) {
            return b.fail("No typo was flagged: the device did not answer the spell checker, so every word passed");
        }
        String summary = "Flagged " + typos + " of " + TYPOS.length + " typos, " + suggested + " with suggestions ("
                + corrected + " with the expected correction), in " + english.warmMs + " ms";
        if (typos < TYPOS.length || suggested < typos || !wrong.isEmpty()) {
            return b.warn(summary + (wrong.isEmpty() ? "" : "; correct words flagged: " + String.join(", ", wrong)));
        }
        return b.pass(summary);
    }

    /** Opens a session for the locale and asks the text twice; a missing session or answer is recorded, not thrown. */
    private static Answers ask(TextServicesManager services, Locale locale, String text) throws Exception {
        Answers answers = new Answers();
        final Listener listener = new Listener();
        SpellCheckerSession session = services.newSpellCheckerSession(
                new SpellCheckerSession.SpellCheckerSessionParams.Builder()
                        .setLocale(locale)
                        .setShouldReferToSpellCheckerLanguageSettings(false)
                        .setSupportedAttributes(SuggestionsInfo.RESULT_ATTR_IN_THE_DICTIONARY
                                | SuggestionsInfo.RESULT_ATTR_LOOKS_LIKE_TYPO
                                | SuggestionsInfo.RESULT_ATTR_HAS_RECOMMENDED_SUGGESTIONS)
                        .build(),
                DIRECT, listener);
        if (session == null) {
            answers.error = "no session (no spell checker for this language)";
            return answers;
        }
        answers.session = true;
        try {
            SpellCheckerInfo info = session.getSpellChecker();
            if (info != null) answers.checker = info.getComponent().flattenToShortString();
            for (int round = 0; round < 2; round++) {
                long start = SystemClock.elapsedRealtime();
                SentenceSuggestionsInfo[] results;
                try {
                    results = listener.ask(session, text, round);
                } catch (TimeoutException e) {
                    continue;
                }
                long ms = SystemClock.elapsedRealtime() - start;
                List<Flag> flags = flags(text, results);
                if (round == 0) {
                    answers.firstMs = ms;
                    answers.first = flags;
                } else {
                    answers.warmMs = ms;
                    answers.warm = flags;
                }
            }
            if (answers.first == null && answers.warm == null) {
                answers.error = "no answer within " + ANSWER_TIMEOUT_MS / 1000 + " s";
            } else if (answers.warm == null) {
                answers.warmMs = answers.firstMs;
            }
        } finally {
            session.close();
        }
        return answers;
    }

    /** The words of the text the answer marks as typos. */
    private static List<Flag> flags(String text, SentenceSuggestionsInfo[] results) {
        List<Flag> flags = new ArrayList<>();
        if (results == null) return flags;
        for (SentenceSuggestionsInfo sentence : results) {
            if (sentence == null) continue;
            for (int i = 0; i < sentence.getSuggestionsCount(); i++) {
                SuggestionsInfo info = sentence.getSuggestionsInfoAt(i);
                if (info == null || (info.getSuggestionsAttributes() & SuggestionsInfo.RESULT_ATTR_LOOKS_LIKE_TYPO) == 0) {
                    continue;
                }
                int offset = sentence.getOffsetAt(i);
                int length = sentence.getLengthAt(i);
                String word = offset >= 0 && length > 0 && offset + length <= text.length()
                        ? text.substring(offset, offset + length) : "[" + offset + "+" + length + "]";
                List<String> suggestions = new ArrayList<>();
                for (int s = 0; s < info.getSuggestionsCount(); s++) suggestions.add(info.getSuggestionAt(s));
                flags.add(new Flag(word, suggestions));
            }
        }
        return flags;
    }

    private static String describe(Answers answers) {
        StringBuilder text = new StringBuilder("spell checker ").append(answers.checker);
        if (answers.error != null) return text.append(", ").append(answers.error).toString();
        if (answers.first == null) text.append(", first question unanswered in ").append(ANSWER_TIMEOUT_MS / 1000).append(" s");
        else text.append(", answered in ").append(answers.firstMs).append(" ms");
        if (answers.warm != null) text.append(" (again ").append(answers.warmMs).append(" ms)");
        List<Flag> flags = answers.best();
        if (flags.isEmpty()) return text.append(", nothing flagged").toString();
        text.append(", flagged: ");
        for (int i = 0; i < flags.size(); i++) text.append(i == 0 ? "" : "; ").append(flags.get(i));
        return text.toString();
    }

    private static boolean same(Locale a, Locale b) {
        return a.getLanguage().equals(b.getLanguage()) && a.getCountry().equals(b.getCountry());
    }

    /** Receives the session's answers on the binder thread; one question at a time. */
    private static final class Listener implements SpellCheckerSession.SpellCheckerSessionListener {
        private volatile CompletableFuture<SentenceSuggestionsInfo[]> mPending;

        SentenceSuggestionsInfo[] ask(SpellCheckerSession session, String text, int sequence) throws Exception {
            CompletableFuture<SentenceSuggestionsInfo[]> pending = new CompletableFuture<>();
            mPending = pending;
            session.getSentenceSuggestions(new TextInfo[] {new TextInfo(text, 0, sequence)}, SUGGESTIONS);
            // Only ever completed with a value: no ExecutionException.
            return pending.get(ANSWER_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        }

        @Override
        public void onGetSuggestions(SuggestionsInfo[] results) {
        }

        @Override
        public void onGetSentenceSuggestions(SentenceSuggestionsInfo[] results) {
            CompletableFuture<SentenceSuggestionsInfo[]> pending = mPending;
            if (pending != null) pending.complete(results);
        }
    }
}
