import test from 'node:test';
import assert from 'node:assert/strict';
import { createServer } from 'node:http';
import { distribution, endpoint, summary, validateSettings, Recorder } from './load-workflows.mjs';

test('nearest-rank percentiles, empty samples and strict slow threshold', () => {
  assert.equal(distribution([]).p99, null);
  const result = distribution(Array.from({length:1000},(_,i)=>i+1));
  assert.equal(result.p50,500);
  assert.equal(result.p95,950);
  assert.equal(result.p99,990);
  assert.equal(result.p999,999);
  assert.equal(distribution([500,501]).over500ms,1);
});

test('route normalization removes IDs and query keys without merging distinct routes', () => {
  for (const segment of ['', 'returns/', 'rejections/', 'resubmissions/']) {
    assert.equal(endpoint('POST',`/api/confirmations/${segment}123/stage-one`),`POST /api/confirmations/${segment}{confirmId}/stage-one`);
  }
  assert.equal(endpoint('POST','/api/authorizations/12/withdraw?idempotencyKey=secret'), 'POST /api/authorizations/{authId}/withdraw');
  assert.equal(endpoint('PATCH','/api/checker/notifications/8/read'),'PATCH /api/checker/notifications/{notificationId}/read');
  assert.equal(endpoint('POST','/api/confirmations/approvals'),'POST /api/confirmations/approvals');
});

test('pooled statistics use request samples, not averages of endpoint percentiles', () => {
  const rows = Array.from({length:99},()=>({endpoint:'GET /fast',ms:1,status:200,ok:true}));
  rows.push({endpoint:'POST /slow',ms:1000,status:500,ok:false});
  const result = summary(rows);
  assert.equal(result.latencyMs.p99,1);
  assert.equal(result.errors,1);
  assert.equal(result.successfulLatencyMs.samples,99);
  assert.equal(result.endpoints[1].successfulLatencyMs.p99,null);
});

test('unsafe targets and unbounded loads are refused', () => {
  const good={origin:'http://localhost:8083',workers:5,cycles:400,mode:'measure',isolated:'yes',database:'MC_LOAD_261116A'};
  assert.equal(validateSettings(good),'http://localhost:8083');
  for(const changes of [{origin:'https://example.com'},{origin:'http://user:pass@localhost:8083'},{workers:11},{cycles:401},{isolated:'no'},{database:'FREEPDB1'}]) {
    assert.throws(()=>validateSettings({...good,...changes}));
  }
});

test('HTTP 200 business failures count as failures and secrets never enter samples', async () => {
  const server=createServer((req,res)=>{res.setHeader('Content-Type','application/json');res.end(JSON.stringify({successful:false,code:'INVALID_TPIN',demoOtp:'654321',sessionToken:'secret-token'}));});
  await new Promise(resolve=>server.listen(0,'127.0.0.1',resolve));
  try {
    const recorder=new Recorder(`http://127.0.0.1:${server.address().port}`,'test');
    await assert.rejects(recorder.call('test','POST','/api/confirmations/42/stage-two',{id:1,token:'secret-token'},{tpin:'1234'}),/INVALID_TPIN/);
    assert.equal(recorder.rows[0].ok,false);
    assert.equal(recorder.rows[0].status,200);
    assert(!/secret-token|654321|1234/.test(JSON.stringify(recorder.rows)));
  } finally { await new Promise(resolve=>server.close(resolve)); }
});
