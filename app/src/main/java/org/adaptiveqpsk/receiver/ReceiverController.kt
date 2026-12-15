package org.adaptiveqpsk.receiver

enum class ReceiverStage {
    INPUT_READY, SIGNAL_PROCESSING, FRAME_DECODE, TRANSPORT_STREAM,
    SERVICE_DISCOVERY, NO_VALID_TRANSPORT_STREAM
}

data class ReceiverSessionReport(
    val stage: ReceiverStage, val pipeline: PipelineReport,
    val services: MpegTsDiscoveryResult?, val statusMessages: List<String>
)

/** Coordinates processing of already acquired, time-ordered, digitized complex I/Q. */
object ReceiverController {
    fun processMeasuredIq(
        floatIq: FloatArray, sampleRateHz: Double, symbolRate: Double
    ): ReceiverSessionReport {
        require(floatIq.size >= 8192 && floatIq.size % 2 == 0) {
            "At least 4096 complex I/Q samples are required."
        }
        val pipeline = SignalPipeline.process(floatIq, sampleRateHz, symbolRate)
        if (pipeline.transportStream.isEmpty()) return ReceiverSessionReport(
            ReceiverStage.NO_VALID_TRANSPORT_STREAM, pipeline, null,
            pipeline.notes + "No validated MPEG-TS is available for service discovery."
        )
        val discovery = MpegTsChannelManager.discover(pipeline.transportStream)
        val stage = if (discovery.services.isNotEmpty())
            ReceiverStage.SERVICE_DISCOVERY else ReceiverStage.TRANSPORT_STREAM
        return ReceiverSessionReport(stage, pipeline, discovery, pipeline.notes + discovery.warnings)
    }
}
