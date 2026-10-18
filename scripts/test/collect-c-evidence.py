"""Write bounded, non-secret run metadata; do not ingest logs or request payloads."""
import argparse, datetime, json, pathlib, re, subprocess
p = argparse.ArgumentParser()
p.add_argument('--run-id', required=True)
p.add_argument('--faultpoint', required=True)
p.add_argument('--correlation-id', required=True)
p.add_argument('--message-id', required=True)
p.add_argument('--assertion', action='append', default=[])
p.add_argument('--artifact', action='append', default=[])
p.add_argument('--output', required=True)
a = p.parse_args()
for value in [a.run_id, a.faultpoint, a.correlation_id, a.message_id, *a.assertion]:
    if not re.fullmatch(r'[A-Za-z0-9_.:-]{1,128}', value):
        p.error('Metadata must be a short identifier, not payload text.')
root = pathlib.Path(subprocess.check_output(['git', 'rev-parse', '--show-toplevel'], text=True).strip()).resolve()
artifacts = []
for value in a.artifact:
    path = (root / value).resolve()
    if not path.is_relative_to(root) or not path.is_file():
        p.error('Artifact must be an existing repository-local file.')
    artifacts.append(str(path.relative_to(root)))
result = dict(runId=a.run_id, commit=subprocess.check_output(['git','rev-parse','HEAD'],text=True).strip(),
    timestamp=datetime.datetime.now(datetime.timezone.utc).isoformat(), faultpoint=a.faultpoint,
    correlationId=a.correlation_id, messageId=a.message_id, assertions=a.assertion, artifacts=artifacts)
pathlib.Path(a.output).write_text(json.dumps(result,indent=2)+'\n',encoding='utf-8')
