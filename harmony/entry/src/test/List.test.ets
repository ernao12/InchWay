import localUnitTest from './LocalUnit.test';
import alertEngineTest from './AlertEngine.test';
import headingTrackerTest from './HeadingTracker.test';
import modelTest from './Model.test';
import replayAlertTest from './ReplayAlert.test';
import userPrefsTest from './UserPrefs.test';
import visionTest from './Vision.test';
import consentFormatTest from './ConsentFormat.test';

export default function testsuite() {
  localUnitTest();
  alertEngineTest();
  headingTrackerTest();
  replayAlertTest();
  userPrefsTest();
  visionTest();
  modelTest();
  consentFormatTest();
}
