import localUnitTest from './LocalUnit.test';
import alertEngineTest from './AlertEngine.test';

export default function testsuite() {
  localUnitTest();
  alertEngineTest();
}
