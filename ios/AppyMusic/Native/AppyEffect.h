#import <AudioToolbox/AudioToolbox.h>
#import <AVFoundation/AVFoundation.h>

NS_ASSUME_NONNULL_BEGIN

/// Everything one deck's sound goes through: the transition's 24 dB filters, the equaliser,
/// karaoke, balance, mono and the fader. Touches nothing when all of it is at rest.
@interface AppyEffect : AUAudioUnit
@property (class, nonatomic, readonly) AudioComponentDescription kind;
+ (void)enroll;
- (void)aimLowPass:(float)low highPass:(float)high;
@property (nonatomic) float fader;
/// Five gains in dB, or nil for a flat sound.
- (void)setBands:(nullable NSArray<NSNumber *> *)bands;
- (void)setLeft:(float)left right:(float)right mono:(BOOL)mono karaoke:(float)karaoke;
/// The loudest sample since this was last asked.
- (float)takePeak;
@end

NS_ASSUME_NONNULL_END
