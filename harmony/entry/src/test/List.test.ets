import localUnitTest from './LocalUnit.test';
import alertEngineTest from './AlertEngine.test';
import headingTrackerTest from './HeadingTracker.test';
import modelTest from './Model.test';
import userPrefsTest from './UserPrefs.test';
import visionTest from './Vision.test';

export default function testsuite() {
  localUnitTest();
  alertEngineTest();
  headingTrackerTest();
  userPrefsTest();
  visionTest();
  modelTest();
}
