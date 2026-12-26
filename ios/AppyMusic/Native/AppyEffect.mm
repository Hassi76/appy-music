/*
 * The filter is BitChord's TransitionFilter (GPL-3.0-or-later) and the equaliser and karaoke are the
 * Android app's Deck.kt, restated in C++ because a render thread may not run Swift or Kotlin.
 */
#import "AppyEffect.h"

#include <atomic>
#include <cmath>
#include <memory>
#include <vector>

namespace {
constexpr float kOpen = 20000.f, kOff = 20.f, kSettled = 1.f;
constexpr float kQ[2] = {0.54120f, 1.30656f};
constexpr float kBands[5] = {60.f, 230.f, 910.f, 3600.f, 14000.f};
constexpr int kMaxChannels = 2;

struct Kernel {
  // Set from the main thread.
  std::atomic<float> wantLow{kOpen}, wantHigh{kOff}, wantFader{1.f};
  std::atomic<float> wantBand[5]{};
  std::atomic<float> wantLeft{1.f}, wantRight{1.f}, wantKaraoke{0.f};
  std::atomic<bool> wantMono{false};
  std::atomic<float> peak{0.f};

  double rate = 44100;
  int channels = 2;
  AUAudioFrameCount most = 4096;
  std::vector<float> scratch[kMaxChannels];

  float low = kOpen, high = kOff, fader = 1.f;
  bool lowOn = false, highOn = false;
  float la1[2], la2[2], la3[2], ha1[2], ha2[2], ha3[2], hk[2];
  float lowState[kMaxChannels][4]{}, highState[kMaxChannels][4]{};
  float made[5]{}, c[5][5]{}, z[kMaxChannels][10]{};
  float trim = 1.f, bass = 0.f;

  void prepare(double sampleRate, int count, AUAudioFrameCount frames) {
    rate = sampleRate;
    channels = std::min(count, kMaxChannels);
    most = frames;
    for (auto &s : scratch) s.assign(frames, 0.f);
    clear();
  }
  void clear() {
    memset(lowState, 0, sizeof lowState);
    memset(highState, 0, sizeof highState);
    memset(z, 0, sizeof z);
    low = wantLow; high = wantHigh; fader = wantFader; bass = 0;
  }
  static float glide(float from, float to) { return std::exp(std::log(from) + (std::log(to) - std::log(from)) * 0.05f); }
  float slope(float hz) const { return (float)std::tan(M_PI * std::min(std::max(hz, 10.f), (float)rate * 0.45f) / rate); }

  void advance() {
    low = glide(low, wantLow);
    high = glide(high, wantHigh);
    lowOn = low < kOpen - kSettled;
    highOn = high > kOff + kSettled;
    if (lowOn) {
      const float g = slope(low);
      for (int s = 0; s < 2; ++s) { const float a = 1 / (1 + g * (g + 1 / kQ[s])); la1[s] = a; la2[s] = g * a; la3[s] = g * g * a; }
    }
    if (highOn) {
      const float g = slope(high);
      for (int s = 0; s < 2; ++s) { hk[s] = 1 / kQ[s]; const float a = 1 / (1 + g * (g + hk[s])); ha1[s] = a; ha2[s] = g * a; ha3[s] = g * g * a; }
    }
  }
  float filter(int ch, float v) {
    if (lowOn) for (int s = 0; s < 2; ++s) {
      float &a = lowState[ch][s * 2], &b = lowState[ch][s * 2 + 1];
      const float v3 = v - b, v1 = la1[s] * a + la2[s] * v3, v2 = b + la2[s] * a + la3[s] * v3;
      a = 2 * v1 - a; b = 2 * v2 - b; v = v2;
    }
    if (highOn) for (int s = 0; s < 2; ++s) {
      float &a = highState[ch][s * 2], &b = highState[ch][s * 2 + 1];
      const float v3 = v - b, v1 = ha1[s] * a + ha2[s] * v3, v2 = b + ha2[s] * a + ha3[s] * v3;
      a = 2 * v1 - a; b = 2 * v2 - b; v -= hk[s] * v1 + v2;
    }
    return v;
  }
  bool equalize() {
    float top = 0;
    bool any = false, changed = false;
    float gain[5];
    for (int i = 0; i < 5; ++i) { gain[i] = wantBand[i]; any |= gain[i] != 0; changed |= gain[i] != made[i]; top = std::max(top, gain[i]); }
    if (!any) { memset(made, 0, sizeof made); return false; }
    if (changed) {
      // Boosts are paid for up front, so a loud master does not clip.
      trim = std::pow(10.f, -top * 0.7f / 20);
      for (int i = 0; i < 5; ++i) {
        made[i] = gain[i];
        const double a = std::pow(10.0, gain[i] / 40.0), w = 2 * M_PI * std::min((double)kBands[i], rate * 0.45) / rate;
        const double alpha = std::sin(w) / 1.8, a0 = 1 + alpha / a;
        c[i][0] = (float)((1 + alpha * a) / a0);
        c[i][1] = c[i][3] = (float)(-2 * std::cos(w) / a0);
        c[i][2] = (float)((1 - alpha * a) / a0);
        c[i][4] = (float)((1 - alpha / a) / a0);
      }
    }
    return true;
  }
  float tone(int ch, float x) {
    x *= trim;
    for (int i = 0; i < 5; ++i) {
      float *s = z[ch] + i * 2;
      const float y = c[i][0] * x + s[0];
      s[0] = c[i][1] * x - c[i][3] * y + s[1];
      s[1] = c[i][2] * x - c[i][4] * y;
      x = y;
    }
    return x;
  }

  void run(AudioBufferList *out, AUAudioFrameCount frames) {
    const int count = std::min((int)out->mNumberBuffers, channels);
    float *data[kMaxChannels] = {(float *)out->mBuffers[0].mData, count > 1 ? (float *)out->mBuffers[1].mData : nullptr};
    const bool eq = equalize();
    const float left = wantLeft, right = wantRight, less = wantKaraoke;
    const bool mono = wantMono;
    const bool placed = count == 2 && (left != 1 || right != 1 || mono || less > 0);
    const float body = (float)(1 - std::exp(-2 * M_PI * 160 / rate));
    float loudest = peak;
    for (AUAudioFrameCount at = 0; at < frames; at += 64) {
      const AUAudioFrameCount end = std::min(at + 64, frames);
      advance();
      const float target = wantFader, step = (target - fader) / 64;
      // The last stretch of a fade lands exactly, so a deck at rest is bit for bit what was in the file.
      const float from = fader;
      for (int ch = 0; ch < count; ++ch) for (AUAudioFrameCount i = at; i < end; ++i) {
        float v = data[ch][i];
        if (lowOn || highOn) v = filter(ch, v);
        if (eq) v = tone(ch, v);
        data[ch][i] = v;
      }
      if (placed) for (AUAudioFrameCount i = at; i < end; ++i) {
        float l = data[0][i], r = data[1][i];
        if (less > 0) {
          // Kick and bass sit in the middle with the voice, so what is under 160 Hz is left alone.
          const float middle = (l + r) / 2;
          bass += (middle - bass) * body;
          const float voice = (middle - bass) * less;
          l -= voice; r -= voice;
        }
        if (mono) l = r = (l + r) / 2;
        data[0][i] = l * left; data[1][i] = r * right;
      }
      if (from != 1.f || target != 1.f) for (int ch = 0; ch < count; ++ch) {
        float g = from;
        for (AUAudioFrameCount i = at; i < end; ++i) { g += step; data[ch][i] *= g; }
      }
      fader = target;
      for (int ch = 0; ch < count; ++ch) for (AUAudioFrameCount i = at; i < end; i += 8) loudest = std::max(loudest, std::fabs(data[ch][i]));
    }
    peak = loudest;
  }
};
}  // namespace

@implementation AppyEffect {
  std::unique_ptr<Kernel> _kernel;
  AUAudioUnitBus *_in, *_out;
  AUAudioUnitBusArray *_ins, *_outs;
}

+ (AudioComponentDescription)kind {
  return {.componentType = kAudioUnitType_Effect, .componentSubType = 'deck', .componentManufacturer = 'Appy'};
}

+ (void)enroll {
  static dispatch_once_t once;
  dispatch_once(&once, ^{ [AUAudioUnit registerSubclass:AppyEffect.class asComponentDescription:AppyEffect.kind name:@"Appy: Deck" version:1]; });
}

- (instancetype)initWithComponentDescription:(AudioComponentDescription)description options:(AudioComponentInstantiationOptions)options error:(NSError **)error {
  if (!(self = [super initWithComponentDescription:description options:options error:error])) return nil;
  _kernel = std::make_unique<Kernel>();
  AVAudioFormat *format = [[AVAudioFormat alloc] initStandardFormatWithSampleRate:44100 channels:2];
  _in = [[AUAudioUnitBus alloc] initWithFormat:format error:nil];
  _out = [[AUAudioUnitBus alloc] initWithFormat:format error:nil];
  _in.maximumChannelCount = _out.maximumChannelCount = kMaxChannels;
  _ins = [[AUAudioUnitBusArray alloc] initWithAudioUnit:self busType:AUAudioUnitBusTypeInput busses:@[_in]];
  _outs = [[AUAudioUnitBusArray alloc] initWithAudioUnit:self busType:AUAudioUnitBusTypeOutput busses:@[_out]];
  self.maximumFramesToRender = 4096;
  return self;
}

- (AUAudioUnitBusArray *)inputBusses { return _ins; }
- (AUAudioUnitBusArray *)outputBusses { return _outs; }
- (BOOL)canProcessInPlace { return YES; }

- (BOOL)allocateRenderResourcesAndReturnError:(NSError **)error {
  if (![super allocateRenderResourcesAndReturnError:error]) return NO;
  _kernel->prepare(_out.format.sampleRate, (int)_out.format.channelCount, self.maximumFramesToRender);
  return YES;
}

- (void)reset { [super reset]; _kernel->clear(); }

- (AUInternalRenderBlock)internalRenderBlock {
  Kernel *kernel = _kernel.get();
  return ^AUAudioUnitStatus(AudioUnitRenderActionFlags *flags, const AudioTimeStamp *time, AUAudioFrameCount frames, NSInteger bus,
                            AudioBufferList *out, const AURenderEvent *events, AURenderPullInputBlock __unsafe_unretained pull) {
    if (!pull) return kAudioUnitErr_NoConnection;
    if (frames > kernel->most) return kAudioUnitErr_TooManyFramesToProcess;
    for (UInt32 i = 0; i < out->mNumberBuffers; ++i) {
      if (!out->mBuffers[i].mData && i < kMaxChannels) out->mBuffers[i].mData = kernel->scratch[i].data();
      out->mBuffers[i].mDataByteSize = frames * sizeof(float);
    }
    AudioUnitRenderActionFlags pulled = 0;
    const AUAudioUnitStatus status = pull(&pulled, time, frames, 0, out);
    if (status != noErr) return status;
    kernel->run(out, frames);
    return noErr;
  };
}

- (void)aimLowPass:(float)low highPass:(float)high {
  _kernel->wantLow = std::min(std::max(low, 10.f), kOpen);
  _kernel->wantHigh = std::min(std::max(high, kOff), 2000.f);
}
- (void)setFader:(float)fader { _kernel->wantFader = fader; }
- (float)fader { return _kernel->wantFader; }
- (void)setBands:(NSArray<NSNumber *> *)bands {
  for (int i = 0; i < 5; ++i) _kernel->wantBand[i] = i < (int)bands.count ? bands[i].floatValue : 0.f;
}
- (void)setLeft:(float)left right:(float)right mono:(BOOL)mono karaoke:(float)karaoke {
  _kernel->wantLeft = left; _kernel->wantRight = right; _kernel->wantMono = mono; _kernel->wantKaraoke = karaoke;
}
- (float)takePeak { return _kernel->peak.exchange(0.f); }
@end
