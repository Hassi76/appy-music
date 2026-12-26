#import <Foundation/Foundation.h>

NS_ASSUME_NONNULL_BEGIN

/// The beat model's two curves, 50 values a second.
@interface AppyBeats : NSObject
@property (nonatomic, readonly) NSData *beats;
@property (nonatomic, readonly) NSData *downbeats;
@end

/// The Android app's C++ analyser and its two ONNX models. Not thread safe: use it from one queue.
@interface AppyNative : NSObject
- (instancetype)initWithBeatModel:(NSString *)beat vocalModel:(NSString *)vocal threads:(int)threads;
/// Tempo, key, energy and cue points of a whole song, as JSON.
- (nullable NSString *)structureOf:(const float *)mono count:(NSInteger)count rate:(double)rate duration:(double)duration;
- (nullable AppyBeats *)beatsIn:(const float *)mono count:(NSInteger)count rate:(double)rate;
/// One value from 0 to 1 a frame: how much of the sound is singing. At most `span` seconds.
- (nullable NSData *)singingIn:(const float *)left right:(const float *)right count:(NSInteger)count rate:(double)rate;
@property (class, nonatomic, readonly) double beatRate;
@property (class, nonatomic, readonly) double vocalRate;
/// The seconds one pass of the vocal model covers.
@property (class, nonatomic, readonly) double span;
/// What went wrong last, for the log.
@property (nonatomic, readonly, nullable) NSString *problem;
@end

NS_ASSUME_NONNULL_END
