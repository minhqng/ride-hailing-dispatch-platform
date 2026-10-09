"""Exercise the deployed RabbitMQ -> Payment -> PostgreSQL path in disposable CI."""
import base64,json,os,time,urllib.request,urllib.error,uuid
from datetime import datetime, timezone
trip,key,message_id=str(uuid.uuid4()),str(uuid.uuid4()),str(uuid.uuid4())
trace_id=uuid.uuid4().hex
body=dict(messageId=message_id,messageType="AuthorizePayment",schemaVersion=1,
    occurredAt=datetime.now(timezone.utc).isoformat(),correlationId="ci-payment-message",causationId=None,
    aggregateId=trip,aggregateVersion=1,payload=dict(tripId=trip,operationKey=key,amountMinor=1000,currency="USD"))
auth=base64.b64encode((os.environ.get('RABBITMQ_USER','ride')+':'+os.environ['RABBITMQ_PASSWORD']).encode()).decode()
publish=dict(properties=dict(message_id=message_id,delivery_mode=2,content_type='application/json',
    headers={'traceparent':'00-'+trace_id+'-0123456789abcdef-01'}),routing_key='payment.authorize',
    payload=json.dumps(body),payload_encoding='string')
req=urllib.request.Request('http://127.0.0.1:15672/api/exchanges/%2f/ride.commands.v1/publish',
    data=json.dumps(publish).encode(),headers={'Content-Type':'application/json','Authorization':'Basic '+auth})
with urllib.request.urlopen(req,timeout=15) as r: assert json.load(r)['routed']
for attempt in range(60):
    try:
        with urllib.request.urlopen('http://127.0.0.1:8085/dev/payment/operations/'+key+'/reconcile',timeout=10) as r:
            result=json.load(r)
        assert result['outcome']=='AUTHORIZED'
        break
    except urllib.error.HTTPError as error:
        if error.code!=404:raise
        time.sleep(0.5)
else:raise AssertionError('Payment broker command did not commit')
print('PASS: deployed broker command committed to PostgreSQL; traceId='+trace_id)
