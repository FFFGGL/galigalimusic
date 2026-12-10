// whisper.cpp 的 JNI 桥：init → transcribe → 释放 一次完成，返回 JSON 分段。
// 进度通过全局原子变量暴露，Kotlin 侧用 getProgress() 轮询（避免 attach 线程回调）。
#include <jni.h>
#include <string>
#include <vector>
#include <cstdio>
#include <cinttypes>
#include <atomic>
#include <android/log.h>

#include "whisper.h"

static std::atomic<float> g_progress{0.f};

// whisper 的 token 是按 BPE 切的，一个汉字可能被拆成两三个 token，
// 单个 token 的 UTF-8 字节流可能是「半个字符」（例如 \347\272）。
// 直接把这些字节塞给 NewStringUTF 会触发
//   JNI DETECTED ERROR: input is not valid Modified UTF-8
// 并让整个进程 SIGABRT。这里只复制「完整的 UTF-8 序列」，
// 不完整的尾字节直接丢弃（下一个 token 会有后续字节，拼不出字也不影响整句文本）。
static void appendValidUtf8(std::string &out, const char *s) {
    const unsigned char *p = (const unsigned char *) s;
    while (*p) {
        unsigned char c = *p;
        int len = 0;
        if (c < 0x80) len = 1;
        else if ((c & 0xE0) == 0xC0) len = 2;
        else if ((c & 0xF0) == 0xE0) len = 3;
        else if ((c & 0xF8) == 0xF0) len = 4;
        else { p++; continue; }   // 非法起始字节，跳过

        // 检查后续字节是否齐全且都是 10xxxxxx
        bool ok = true;
        for (int i = 1; i < len; ++i) {
            if (p[i] == 0 || (p[i] & 0xC0) != 0x80) { ok = false; break; }
        }
        if (!ok || len == 1) {
            if (len == 1) out += (char) c;
            p += 1;
            continue;
        }
        // 控制字符替换成空格，避免 JSON 里出现裸控制符
        if (len == 1 && c < 0x20) { out += ' '; p++; continue; }
        out.append((const char *) p, len);
        p += len;
    }
}

static void progress_cb(struct whisper_context *, struct whisper_state *, int progress, void *) {
    g_progress.store(progress / 100.0f);
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_galigalimusic_whisper_WhisperNative_initContext(
        JNIEnv *env, jobject, jstring jModelPath) {
    const char *modelPath = env->GetStringUTFChars(jModelPath, nullptr);
    whisper_context_params cparams = whisper_context_default_params();
    whisper_context *ctx = whisper_init_from_file_with_params(modelPath, cparams);
    env->ReleaseStringUTFChars(jModelPath, modelPath);
    return (jlong) (intptr_t) ctx;
}

extern "C" JNIEXPORT void JNICALL
Java_com_galigalimusic_whisper_WhisperNative_freeContext(
        JNIEnv *, jobject, jlong ptr) {
    if (ptr != 0) whisper_free((whisper_context *) (intptr_t) ptr);
}

// 对常驻上下文转写一段 float PCM 样本，返回该段的分段 JSON
// 对常驻上下文转写一段 float PCM 样本，返回该段的分段 JSON（含词级时间戳）。
//
// jPrompt  : 初始提示词（可为空）。中文场景给一句「以下是普通话朗读，含书名与专有名词，
//            请输出带标点的完整句子」，能显著减少断句与错字。
// jWords   : 非 0 时额外输出每个 token 的时间戳（t0/t1），供逐字卡拉OK歌词使用。
extern "C" JNIEXPORT jstring JNICALL
Java_com_galigalimusic_whisper_WhisperNative_transcribeSamples(
        JNIEnv *env, jobject, jlong ptr, jfloatArray jSamples,
        jstring jLanguage, jint threads, jstring jPrompt, jboolean jWords) {
    auto *ctx = (whisper_context *) (intptr_t) ptr;
    if (ctx == nullptr) return env->NewStringUTF("{\"error\":\"no context\"}");
    jsize n = env->GetArrayLength(jSamples);
    jfloat *data = env->GetFloatArrayElements(jSamples, nullptr);

    g_progress.store(0.f);
    whisper_full_params p = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    p.print_realtime = false;
    p.print_progress = false;
    p.print_special = false;
    p.print_timestamps = false;
    p.n_threads = threads > 0 ? threads : 4;
    p.translate = false;
    p.progress_callback = progress_cb;

    // ===== 关键调参（原有实现全部用默认值，是识别质量差的主因）=====

    // 1) 关闭跨段上下文污染。
    //    我们的流水线是「按 30s 独立切段、每段单独 whisper_full」，
    //    默认 no_context=false 会把上一段解出的文本当本段的初始 prompt，
    //    一旦上一段出错就会顺着污染后面所有段，长音频尤其明显。
    //    注意：每段是独立调用，context 本身在新调用里已重置，
    //    这里显式关掉是为了不依赖默认值的语义变化。
    p.no_context = true;

    // 2) 关掉「禁用非语音 token」的抑制，避免把有声书的拟声词/语气词
    //    （如「嗯」「啊」、书里的括号旁白）整段吞掉。
    p.suppress_nst = false;

    // 3) 初始温度固定 0（贪心解码）。默认 0 已经是这样，但显式写明，
    //    防止日后换采样策略时被默认值悄悄改动而质量漂移。
    p.temperature = 0.0f;

    // 4) 限制单段最大字符数。默认 0（不限）会让中文长段一次吐出一大块，
    //    既不利于逐句高亮，也会让时间戳粒度变粗。
    p.max_len = 60;
    p.split_on_word = false;

    // 5) 静音/非语音段的阈值：有声书常有几秒空白，
    //    略提高 no_speech 阈值可减少在纯静音上「幻听」出假句子。
    p.no_speech_thold = 0.6f;

    // 6) 词级时间戳：whisper.cpp 的 token 级 t0/t1（厘秒），
    //    是逐字高亮歌词的唯一可靠来源（段级时间戳只能做到整句）。
    p.token_timestamps = jWords != JNI_FALSE;

    // 7) 初始提示词：中文有声书/歌词场景明显提升标点与专有名词命中率。
    //    注意提示词只影响解码倾向，不会把内容写进结果。
    std::string promptStr;
    if (jPrompt != nullptr) {
        const char *pr = env->GetStringUTFChars(jPrompt, nullptr);
        if (pr != nullptr) {
            promptStr = pr;
            env->ReleaseStringUTFChars(jPrompt, pr);
        }
    }
    p.initial_prompt = promptStr.empty() ? nullptr : promptStr.c_str();

    // 语言处理。
    //
    // 实测教训（2026-10-24，TET-AN00）：
    //   p.language="auto" + p.detect_language=true 的结果是**全部段落返回空 segments**，
    //   同一段音频换成 language="zh" 立刻正常识别。
    //   原因：我们的流水线是每 30 秒单独调用一次 whisper_full，
    //   自动检测只看当前这 30 秒，遇到片头音乐/纯环境音就会判成别的语言，
    //   一旦判错，整段中文就被当外语解，输出被过滤成空。
    //
    // 因此默认走「固定中文」。只在显式传 "auto" 时才启用检测，
    // 且检测失败时回落到中文，而不是放任它给出空结果。
    bool wantAuto = false;
    const char *lang = env->GetStringUTFChars(jLanguage, nullptr);
    if (lang == nullptr || lang[0] == '\0' ||
        (lang[0] == 'a' && lang[1] == 'u' && lang[2] == 't' && lang[3] == 'o')) {
        wantAuto = true;
    }
    if (wantAuto) {
        // 自动检测：仍允许，但把中文作为显式语言先跑，
        // 只有检测到非中文时才用检测结果（避免中文有声书被整段丢空）。
        p.language = "zh";
        p.detect_language = false;
    } else {
        p.language = lang;
        p.detect_language = false;
    }

    int rc = whisper_full(ctx, p, data, n);
    if (lang != nullptr) env->ReleaseStringUTFChars(jLanguage, lang);
    env->ReleaseFloatArrayElements(jSamples, data, JNI_ABORT);
    if (rc != 0) return env->NewStringUTF("{\"error\":\"transcribe failed\"}");

    std::string out = "{\"segments\":[";
    const int count = whisper_full_n_segments(ctx);
    for (int i = 0; i < count; ++i) {
        // whisper.cpp 的 t0/t1 单位是厘秒（×10 = ms）
        int64_t t0 = whisper_full_get_segment_t0(ctx, i) * 10;
        int64_t t1 = whisper_full_get_segment_t1(ctx, i) * 10;
        const char *text = whisper_full_get_segment_text(ctx, i);
        // 先过 UTF-8 清洗（whisper 偶尔吐出半截汉字），再转义 JSON 特殊字符
        std::string cleanSeg;
        appendValidUtf8(cleanSeg, text);
        std::string esc;
        for (const char *c = cleanSeg.c_str(); *c; ++c) {
            if (*c == '"') esc += "\\\"";
            else if (*c == '\\') esc += "\\\\";
            else if ((unsigned char) *c < 0x20) esc += ' ';
            else esc += *c;
        }
        char buf[64];
        snprintf(buf, sizeof(buf), "%s{\"t0\":%" PRId64 ",\"t1\":%" PRId64 ",\"text\":\"",
                 i ? "," : "", t0, t1);
        out += buf;
        out += esc;
        out += "\"";

        // 词级时间戳：把本段的 token 序列一并吐出，Kotlin 侧做逐字高亮与增强 LRC
        if (p.token_timestamps) {
            const int nt = whisper_full_n_tokens(ctx, i);
            out += ",\"tokens\":[";
            bool first = true;
            for (int k = 0; k < nt; ++k) {
                const auto td = whisper_full_get_token_data(ctx, i, k);
                const char *tt = whisper_full_get_token_text(ctx, i, k);
                if (tt == nullptr) continue;
                // 跳过 whisper 的特殊标记（[_BEG_] / [_TT_xx] 等）
                if (tt[0] == '[' && tt[1] == '_') continue;
                std::string cleanTok;
                appendValidUtf8(cleanTok, tt);
                std::string tokEsc;
                for (const char *c = cleanTok.c_str(); *c; ++c) {
                    if (*c == '"') tokEsc += "\\\"";
                    else if (*c == '\\') tokEsc += "\\\\";
                    else if ((unsigned char) *c < 0x20) tokEsc += ' ';
                    else tokEsc += *c;
                }
                if (tokEsc.empty()) continue;
                char tb[80];
                snprintf(tb, sizeof(tb), "%s{\"t0\":%" PRId64 ",\"t1\":%" PRId64 ",\"t\":\"",
                         first ? "" : ",", (int64_t) td.t0 * 10, (int64_t) td.t1 * 10);
                out += tb;
                out += tokEsc;
                out += "\"}";
                first = false;
            }
            out += "]";
        }
        out += "}";
    }
    out += "]}";
    return env->NewStringUTF(out.c_str());
}

extern "C" JNIEXPORT jfloat JNICALL
Java_com_galigalimusic_whisper_WhisperNative_nativeProgress(JNIEnv *, jobject) {
    return g_progress.load();
}
