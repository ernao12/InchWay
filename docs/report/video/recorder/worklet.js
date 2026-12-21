// 录音页的采样处理器：把麦克风的原始采样（第一个声道）原样转给页面，页面自己编码成 WAV。
class Recorder extends AudioWorkletProcessor {
  process(inputs) {
    const channel = inputs[0]?.[0];
    if (channel) this.port.postMessage(channel.slice(0));
    return true;
  }
}

registerProcessor('recorder', Recorder);
