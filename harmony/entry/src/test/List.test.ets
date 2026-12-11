import localUnitTest from './LocalUnit.test';
import alertEngineTest from './AlertEngine.test';
import headingTrackerTest from './HeadingTracker.test';
import userPrefsTest from './UserPrefs.test';

export default function testsuite() {
  localUnitTest();
  alertEngineTest();
  headingTrackerTest();
  userPrefsTest();
}
