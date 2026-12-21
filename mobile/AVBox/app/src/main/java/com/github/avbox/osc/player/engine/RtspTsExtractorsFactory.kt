package com.github.avbox.osc.player.engine

import android.net.Uri
import androidx.media3.common.util.TimestampAdjuster
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import androidx.media3.extractor.ts.TsExtractor

/**
 * 本地 RTSP->HTTP-TS 代理专用提取器工厂。
 *
 * 为什么不用默认工厂：ProgressiveMediaSource 的 BundledExtractorsAdapter 会依次 sniff
 * DefaultExtractorsFactory 里十几个 extractor，AC3/ADTS/MP3 等短嗅探器在 TS 流上
 * 有低概率误判；这里只给一个 TsExtractor，链路确定、出错信息也只可能来自 TS 解析。
 * MODE_MULTI_PMT 兼容运营商 IPTV 下发的多 PMT/多节目 TS。
 * 构造参数与 IsoExtractorsFactory 保持同一套 media3 1.11.1 签名。
 */
class RtspTsExtractorsFactory : ExtractorsFactory {

    override fun createExtractors(): Array<Extractor> = arrayOf(newExtractor())

    override fun createExtractors(
        uri: Uri,
        responseHeaders: Map<String, List<String>>,
    ): Array<Extractor> = arrayOf(newExtractor())

    private fun newExtractor(): Extractor = TsExtractor(
        TsExtractor.MODE_MULTI_PMT,
        0,
        DefaultSubtitleParserFactory(),
        TimestampAdjuster(0),
        DefaultTsPayloadReaderFactory(),
        TsExtractor.DEFAULT_TIMESTAMP_SEARCH_BYTES,
    )
}
