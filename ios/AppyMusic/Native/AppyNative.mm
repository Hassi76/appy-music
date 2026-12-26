/*
 * The same passes as BeatTracker.kt and VocalTracker.kt in the Android app, which are ported from
 * Orchard (https://github.com/SFG5453/Orchard). Copyright (C) 2026 SFG545, Kushagra Singh.
 * AGPL-3.0-or-later, combined here with GPL-3.0 code under section 13 of both licences.
 */
#import "AppyNative.h"

#include <algorithm>
#include <cmath>
#include <memory>
#include <string>
#include <vector>

#include "onnxruntime_cxx_api.h"

#include "analyzer/audio_analysis.h"
#include "analyzer/mel_spectrogram.h"
#include "analyzer/resampler.h"
#include "analyzer/vocal_spectrogram.h"

using namespace bitchord::smart;

namespace {
constexpr size_t kChunk = 1500, kBorder = 6;
constexpr size_t kVocalFrames = 960;

void Number(std::string &out, double value) {
  if (!std::isfinite(value)) { out += "null"; return; }
  char text[32];
  snprintf(text, sizeof(text), "%.6g", value);
  out += text;
}
void Text(std::string &out, const std::string &value) {
  out += '"';
  for (char c : value) if (c >= 32 && c < 127 && c != '"' && c != '\\') out += c;
  out += '"';
}
void Field(std::string &out, const char *name, double value) {
  out += '"'; out += name; out += "\":"; Number(out, value); out += ',';
}
template <typename T, typename F> void List(std::string &out, const char *name, const std::vector<T> &all, F each) {
  out += '"'; out += name; out += "\":[";
  for (size_t i = 0; i < all.size(); ++i) { if (i) out += ','; each(all[i]); }
  out += "],";
}
NSData *Bytes(const std::vector<float> &values) {
  return [NSData dataWithBytes:values.data() length:values.size() * sizeof(float)];
}
std::vector<float> At(const std::vector<float> &in, double from, double to) {
  return std::abs(from - to) > 1.0 ? Resample(in, from, to) : in;
}
}  // namespace

@interface AppyBeats ()
@property (nonatomic) NSData *beats;
@property (nonatomic) NSData *downbeats;
@end
@implementation AppyBeats
@end

@implementation AppyNative {
  std::unique_ptr<Ort::Env> _env;
  std::unique_ptr<Ort::Session> _beat, _vocal;
  NSString *_beatPath, *_vocalPath;
  int _threads;
}

+ (double)beatRate { return kBeatSpectrogramSampleRate / kBeatSpectrogramHop; }
+ (double)vocalRate { return kVocalSpectrogramSampleRate / kVocalSpectrogramHop; }
+ (double)span { return (kVocalFrames - 2) * kVocalSpectrogramHop / kVocalSpectrogramSampleRate; }

- (instancetype)initWithBeatModel:(NSString *)beat vocalModel:(NSString *)vocal threads:(int)threads {
  if ((self = [super init])) { _beatPath = beat; _vocalPath = vocal; _threads = threads; }
  return self;
}

- (Ort::Session *)open:(std::unique_ptr<Ort::Session> &)session path:(NSString *)path {
  if (session) return session.get();
  if (!_env) _env = std::make_unique<Ort::Env>(ORT_LOGGING_LEVEL_ERROR, "appy");
  Ort::SessionOptions options;
  options.SetIntraOpNumThreads(_threads);
  options.SetGraphOptimizationLevel(ORT_ENABLE_ALL);
  // The arena keeps every block it ever needed, which a player in the background cannot afford.
  options.DisableCpuMemArena();
  options.DisableMemPattern();
  session = std::make_unique<Ort::Session>(*_env, path.UTF8String, options);
  return session.get();
}

- (nullable NSString *)structureOf:(const float *)mono count:(NSInteger)count rate:(double)rate duration:(double)duration {
  std::vector<float> samples(mono, mono + count);
  samples = At(samples, rate, 11025.0);
  if (samples.empty()) return nil;
  const AnalysisResult r = AnalyzeAudio(samples, 11025.0, duration);
  std::string out = "{";
  Field(out, "bpm", r.bpm);
  Field(out, "beatInterval", r.beat_interval);
  Field(out, "firstBeat", r.first_beat);
  Field(out, "beatConfidence", r.beat_confidence);
  Field(out, "keyConfidence", r.key_confidence);
  Field(out, "audibleStartTime", r.audible_start_time);
  Field(out, "pickupTime", r.pickup_time);
  Field(out, "introEndTime", r.intro_end_time);
  Field(out, "outroStartTime", r.outro_start_time);
  Field(out, "contentEndTime", r.content_end_time);
  Field(out, "mixInTime", r.mix_in_time);
  Field(out, "mixOutTime", r.mix_out_time);
  Field(out, "vocalProbability", r.vocal_probability);
  auto number = [&](double v) { Number(out, v); };
  auto point = [&](const EnergyPoint &p) { out += "{\"t\":"; Number(out, p.time); out += ",\"e\":"; Number(out, p.energy); out += '}'; };
  auto cue = [&](const MixCuePoint &p) { out += "{\"t\":"; Number(out, p.time); out += ",\"s\":"; Number(out, p.score); out += ",\"y\":"; Text(out, p.type); out += '}'; };
  List(out, "downbeats", r.downbeats, number);
  List(out, "phraseBoundaries", r.phrase_boundaries, number);
  List(out, "vocalActivityMask", r.vocal_activity_mask, number);
  List(out, "energyCurve", r.energy_curve, point);
  List(out, "lowEnergyCurve", r.low_energy_curve, point);
  List(out, "mixInCandidates", r.mix_in_candidates, cue);
  List(out, "mixOutCandidates", r.mix_out_candidates, cue);
  out += "\"key\":";
  Text(out, r.key);
  out += '}';
  return [NSString stringWithUTF8String:out.c_str()];
}

- (nullable AppyBeats *)beatsIn:(const float *)mono count:(NSInteger)count rate:(double)rate {
  try {
    const BeatSpectrogram mel = ComputeBeatSpectrogram(At(std::vector<float>(mono, mono + count), rate, kBeatSpectrogramSampleRate), kBeatSpectrogramSampleRate);
    const size_t bands = kBeatSpectrogramMels, frames = mel.values.size() / bands;
    if (frames == 0) return nil;
    Ort::Session *session = [self open:_beat path:_beatPath];
    std::vector<float> beats(frames), downbeats(frames);
    Ort::AllocatorWithDefaultOptions allocator;
    auto input = session->GetInputNameAllocated(0, allocator);
    auto first = session->GetOutputNameAllocated(0, allocator), second = session->GetOutputNameAllocated(1, allocator);
    const char *inputs[] = {input.get()}, *outputs[] = {first.get(), second.get()};
    const auto memory = Ort::MemoryInfo::CreateCpu(OrtDeviceAllocator, OrtMemTypeDefault);

    // The model has no context at a chunk's edges, so a border is thrown away on each side.
    for (size_t start = 0; start < frames; start += kChunk - 2 * kBorder) {
      const size_t length = std::min(kChunk, frames - start);
      if (length <= 2 * kBorder && start > 0) break;
      const int64_t shape[] = {1, (int64_t)length, (int64_t)bands};
      Ort::Value tensor = Ort::Value::CreateTensor<float>(memory, const_cast<float *>(mel.values.data()) + start * bands, length * bands, shape, 3);
      auto result = session->Run(Ort::RunOptions{nullptr}, inputs, &tensor, 1, outputs, 2);
      const float *b = result[0].GetTensorData<float>(), *d = result[1].GetTensorData<float>();
      const bool last = start + length >= frames;
      for (size_t i = start == 0 ? 0 : kBorder; i < (last ? length : length - kBorder); ++i) {
        beats[start + i] = b[i];
        downbeats[start + i] = d[i];
      }
      if (last) break;
    }
    AppyBeats *found = [AppyBeats new];
    found.beats = Bytes(beats);
    found.downbeats = Bytes(downbeats);
    return found;
  } catch (const std::exception &e) {
    _problem = @(e.what());
    return nil;
  }
}

- (nullable NSData *)singingIn:(const float *)left right:(const float *)right count:(NSInteger)count rate:(double)rate {
  try {
    count = std::min(count, (NSInteger)(AppyNative.span * rate));
    if (count <= 0) return nil;
    const size_t bins = kVocalSpectrogramBins;
    VocalSpectrogram mix = ComputeVocalSpectrogram({
      At(std::vector<float>(left, left + count), rate, kVocalSpectrogramSampleRate),
      At(std::vector<float>(right, right + count), rate, kVocalSpectrogramSampleRate),
    }, kVocalSpectrogramSampleRate);
    const size_t frames = mix.values.size() / (2 * bins);
    if (frames == 0 || frames > kVocalFrames) return nil;
    std::vector<float> padded(2 * bins * kVocalFrames, 0.f);
    for (size_t row = 0; row < 2 * bins; ++row)
      std::copy_n(mix.values.begin() + row * frames, frames, padded.begin() + row * kVocalFrames);

    Ort::Session *session = [self open:_vocal path:_vocalPath];
    Ort::AllocatorWithDefaultOptions allocator;
    auto input = session->GetInputNameAllocated(0, allocator);
    auto output = session->GetOutputNameAllocated(0, allocator);
    const char *inputs[] = {input.get()}, *outputs[] = {output.get()};
    const auto memory = Ort::MemoryInfo::CreateCpu(OrtDeviceAllocator, OrtMemTypeDefault);
    const int64_t shape[] = {1, 2, (int64_t)bins, (int64_t)kVocalFrames};
    Ort::Value tensor = Ort::Value::CreateTensor<float>(memory, padded.data(), padded.size(), shape, 4);
    auto result = session->Run(Ort::RunOptions{nullptr}, inputs, &tensor, 1, outputs, 1);
    const float *target = result[0].GetTensorData<float>();

    const size_t low = (size_t)std::floor(200.0 * kVocalSpectrogramFft / kVocalSpectrogramSampleRate);
    const size_t high = std::min((size_t)std::ceil(4000.0 * kVocalSpectrogramFft / kVocalSpectrogramSampleRate), bins - 1);
    std::vector<float> curve(frames);
    for (size_t frame = 0; frame < frames; ++frame) {
      double sum = 0;
      int seen = 0;
      for (size_t channel = 0; channel < 2; ++channel)
        for (size_t bin = low; bin <= high; ++bin) {
          const size_t at = (channel * bins + bin) * kVocalFrames + frame;
          if (padded[at] <= 1e-6f) continue;
          sum += std::clamp(target[at] / padded[at], 0.f, 1.f);
          ++seen;
        }
      curve[frame] = seen ? (float)(sum / seen) : 0.f;
    }
    return Bytes(curve);
  } catch (const std::exception &e) {
    _problem = @(e.what());
    return nil;
  }
}
@end
