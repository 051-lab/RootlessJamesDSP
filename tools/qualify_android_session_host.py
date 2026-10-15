#!/usr/bin/env python3
"""Build real Android session + shared core on host; no JNI/device claim."""
import argparse
import json
import os
from pathlib import Path
import subprocess
parser=argparse.ArgumentParser(description=__doc__)
parser.add_argument('--output',type=Path,required=True)
args=parser.parse_args()
output=args.output.resolve();output.mkdir(parents=True,exist_ok=False)
root=Path(__file__).resolve().parents[1]
report={'status':'running','scope':'host production session and core only','commands':[]}
env=dict(os.environ,ASAN_OPTIONS='detect_leaks=1:halt_on_error=1',UBSAN_OPTIONS='halt_on_error=1:print_stacktrace=1')
try:
    report['revision']=subprocess.check_output(['git','rev-parse','HEAD'],cwd=root,text=True).strip()
    report['source_status']=subprocess.check_output(['git','status','--porcelain'],cwd=root,text=True).strip()
    for command in [
        ['cmake','-S',str(root/'tests/native'),'-B',str(output/'build'),'-DCMAKE_BUILD_TYPE=Debug','-DJDSP_ENABLE_SANITIZERS=ON'],
        ['cmake','--build',str(output/'build'),'--parallel','8'],
        ['ctest','--test-dir',str(output/'build'),'--output-on-failure'],
    ]:
        log=output/f'command-{len(report["commands"])}.log'
        with log.open('w') as handle:
            result=subprocess.run(command,env=env,stdout=handle,stderr=subprocess.STDOUT,timeout=600)
        report['commands'].append({'argv':command,'exit_code':result.returncode,'log':str(log)})
        if result.returncode:raise RuntimeError(f'Command failed; inspect {log}')
    report['status']='pass'
except (OSError,RuntimeError,subprocess.TimeoutExpired) as error:
    report.update(status='fail',error=str(error))
(output/'summary.json').write_text(json.dumps(report,indent=2)+'\n')
print(report['status'],report.get('error',''),flush=True)
raise SystemExit(report['status']!='pass')
