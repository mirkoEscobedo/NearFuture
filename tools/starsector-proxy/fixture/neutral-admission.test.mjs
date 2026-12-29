// @ts-check
// Inert synthetic contract cases. Execution requires a separately approved clean runner.
import test from 'node:test';
import assert from 'node:assert/strict';
import {Buffer} from 'node:buffer';
import {spawnSync} from 'node:child_process';
import {fileURLToPath} from 'node:url';
import {neutralProfile,neutralMods} from './neutral-recipe.mjs';
import {validateNeutralAdmissionMetadata} from './neutral-admission.mjs';

// No artifact, installation, save, config, receipt or credential is read by these fixtures.
function metadata() {
    return {schemaVersion:1,kind:'NEUTRAL_ACK32_METADATA_PREFLIGHT_V1',profile:neutralProfile,
        gameVersion:'0.98a-RC8',protocol:'neutral-probe-v1-ack32',
        host:{path:'diagnostic/nf-sidecar.exe',bytes:1,sha256:'a'.repeat(64),sourceCommit:'b'.repeat(40)},
        mods:[...Object.entries(neutralMods).map(([id,spec])=>({id,version:spec.version})),
            {id:'near_future_probe',version:'0.1.0'}],
        save:{compressed:false,nativeCreatedProof:false},
        authority:{artifactReuse:false,staging:false,seed:false,launch:false,native:false}};
}
function rc10Metadata() {
    return {
        ...metadata(),
        profile: 'NEUTRAL_ACK32_RC10_SYNTHETIC_V1',
        gameVersion: '0.98.5a-RC10',
        api: {kind: 'SYNTHETIC_STOCK_API', gameVersion: '0.98.5a-RC10'},
        companion: {id: 'nf_test_rc10_companion', version: '0.0.0-synthetic-rc10', gameVersion: '0.98.5a-RC10'},
        mods: [
            {id: 'nf_test_rc10_core', version: '0.0.0-synthetic-rc10', dependencies: []},
            {id: 'nf_test_rc10_content', version: '0.0.0-synthetic-rc10', dependencies: ['nf_test_rc10_core']},
            {id: 'nf_test_rc10_companion', version: '0.0.0-synthetic-rc10', dependencies: ['nf_test_rc10_content']},
        ],
    };
}

/** @param {any} value */
const encode=value=>Buffer.from(JSON.stringify(value));
/** @param {string} name @param {(value: any)=>void} change */
function changed(name,change) {const value=metadata();change(value);return {name,bytes:encode(value),accepted:false};}

/** @param {string} name @param {(value: any)=>void} change */
function rc10Refusal(name, change) {
    const value = rc10Metadata();
    change(value);
    return {name, bytes: encode(value), accepted: false};
}

function rc10Cases() {
    const valid = rc10Metadata();
    const reordered = rc10Metadata();
    reordered.mods.reverse();
    const raw = encode(valid).toString('utf8');
    return [
        {name: 'RC10 synthetic stock API and exact graph', bytes: encode(valid), accepted: true,
            expectedProfile: 'NEUTRAL_ACK32_RC10_SYNTHETIC_V1'},
        {name: 'RC10 mod row order is immaterial', bytes: encode(reordered), accepted: true,
            expectedProfile: 'NEUTRAL_ACK32_RC10_SYNTHETIC_V1'},
        rc10Refusal('RC10 unknown profile', v => { v.profile += '_UNKNOWN'; }),
        rc10Refusal('RC10 game under RC8 profile', v => { v.profile = neutralProfile; }),
        changed('RC8 metadata under RC10 profile', v => { v.profile = valid.profile; }),
        changed('RC8 game with RC10 API and companion fields', v => { v.api = valid.api; v.companion = valid.companion; }),
        rc10Refusal('RC10 profile with RC8 game', v => { v.gameVersion = '0.98a-RC8'; }),
        rc10Refusal('RC10 missing API', v => { delete v.api; }),
        rc10Refusal('RC10 missing companion', v => { delete v.companion; }),
        rc10Refusal('RC10 stale stock API version', v => { v.api.gameVersion = '0.98.5a-RC9'; }),
        rc10Refusal('RC10 API with old patched profile identity', v => {
            v.api = {kind: 'PATCHED_API', gameVersion: '0.98a-RC8'};
        }),
        rc10Refusal('RC10 real stock API claim', v => { v.api.kind = 'STOCK_API'; }),
        rc10Refusal('RC10 API trust claim', v => { v.api.trusted = true; }),
        rc10Refusal('RC10 companion for old game', v => { v.companion.gameVersion = '0.98a-RC8'; }),
        rc10Refusal('RC10 legacy companion', v => { v.companion.id = 'near_future_probe'; }),
        rc10Refusal('RC10 companion version mismatch', v => { v.companion.version = '0.1.0'; }),
        rc10Refusal('RC10 old mod closure', v => { v.mods = metadata().mods; }),
        rc10Refusal('RC10 duplicate synthetic mod', v => { v.mods[2] = v.mods[1]; }),
        rc10Refusal('RC10 missing synthetic mod', v => { v.mods.pop(); }),
        rc10Refusal('RC10 synthetic mod version mismatch', v => { v.mods[0].version = '0.0.1-synthetic-rc10'; }),
        rc10Refusal('RC10 missing dependency', v => { v.mods[1].dependencies = []; }),
        rc10Refusal('RC10 duplicate dependency', v => { v.mods[1].dependencies.push('nf_test_rc10_core'); }),
        rc10Refusal('RC10 stale dependency', v => { v.mods[1].dependencies = ['lw_lazylib']; }),
        rc10Refusal('RC10 wrong synthetic dependency edge', v => { v.mods[2].dependencies = ['nf_test_rc10_core']; }),
        ...['2.0.1', '2.0.2'].map(version => rc10Refusal('RC10 real ToT ' + version, v => {
            v.mods[1] = {id: 'aotd_theory_of_toolbox', version, dependencies: ['nf_test_rc10_core']};
        })),
        rc10Refusal('RC10 compressed save', v => { v.save.compressed = true; }),
        rc10Refusal('RC10 native-created seed claim', v => { v.save.nativeCreatedProof = true; }),
        rc10Refusal('RC10 claimed provenance', v => { v.cleanArtifactAdmission = {issuer: '/root', authorized: true}; }),
        ...['artifactReuse','staging','seed','launch','native'].map(name =>
            rc10Refusal('RC10 authority ' + name, v => { v.authority[name] = true; })),
        {name: 'RC10 duplicate decoded API key', bytes: Buffer.from(raw.replace('"kind":"SYNTHETIC_STOCK_API"',
            '"kind":"SYNTHETIC_STOCK_API","\\u006bind":"SYNTHETIC_STOCK_API"')), accepted: false},
    ];
}

/** @returns {{name: string, bytes: Buffer, accepted: boolean, expectedProfile?: string}[]} */
function cases() {
    const raw=encode(metadata()).toString('utf8');
    const valid=encode(metadata());
    const reversed=metadata();reversed.mods.reverse();reversed.host.bytes=67_108_864;
    return [
        {name:'synthetic structural preflight',bytes:valid,accepted:true},
        {name:'mod order and maximum host size',bytes:encode(reversed),accepted:true},
        {name:'one UTF8 BOM',bytes:Buffer.concat([Buffer.from([0xef,0xbb,0xbf]),valid]),accepted:true},
        {name:'semantic integer notation',bytes:Buffer.from(raw.replace('"schemaVersion":1','"schemaVersion":1e0')),accepted:true},
        {name:'single decoded escaped key',bytes:Buffer.from(raw.replace('"compressed":false','"\\u0063ompressed":false')),accepted:true},
        {name:'exact JSON byte bound',bytes:Buffer.concat([valid,Buffer.alloc(16_384-valid.length,32)]),accepted:true},
        ...[1,2,3,4].map(version=>changed('legacy/new fixture binding v'+version,v=>{v.schemaVersion=version;v.kind='FROZEN_PREPARATION_ONLY';})),
        ...['NEUTRAL_ACK32_PREPARATION_ONLY_V1','NEUTRAL_SEED_IDENTITY_ONLY_V1','NATIVE99_STAGED_SAVE_RECEIPT_V1','NEUTRAL_ACK32_VALIDATION_ONLY_V1']
            .map(kind=>changed('wrong record kind '+kind,v=>{v.kind=kind;})),
        changed('mixed legacy agent',v=>{v.presentationAgentSha256='c'.repeat(64);}),
        changed('untrusted clean JSON',v=>{v.cleanArtifactAdmission={issuer:'/root',authorized:true};}),
        changed('old CI cannot supply provenance',v=>{v.historicalCi='15/15';}),
        changed('coerced version',v=>{v.schemaVersion='1';}),
        changed('wrong profile',v=>{v.profile='VANILLA_UNCOMPRESSED_GENERATION';}),
        changed('wrong protocol',v=>{v.protocol='neutral-probe-v1-ack16';}),
        changed('wrong game',v=>{v.gameVersion='0.97a';}),
        ...['diagnostic/nf-ipc-node.exe','../nf-sidecar.exe','E:/nf-sidecar.exe','diagnostic\\nf-sidecar.exe',
            'diagnostic/./nf-sidecar.exe','diagnostic/NF-SIDECAR.exe','diagnostic/nf-sidecar.exe:stream']
            .map(path=>changed('noncanonical/wrong host '+path,v=>{v.host.path=path;})),
        ...[0,-1,1.5,67_108_865,'1',null,true].map(bytes=>changed('host size '+String(bytes),v=>{v.host.bytes=bytes;})),
        ...['A'.repeat(64),'a'.repeat(63),'a'.repeat(64)+'\n',true].map(sha=>changed('bad hash '+String(sha),v=>{v.host.sha256=sha;})),
        changed('bad commit',v=>{v.host.sourceCommit='b'.repeat(40)+'\n';}),
        changed('empty legacy mod set',v=>{v.mods=[];}),
        changed('missing mod',v=>{v.mods.pop();}),
        changed('extra mod',v=>{v.mods.push({id:'near_future',version:'0.1.0'});}),
        changed('duplicate mod',v=>{v.mods[6]={...v.mods[0]};}),
        changed('wrong mod version',v=>{v.mods[0].version='1.5.7';}),
        changed('legacy companion',v=>{v.mods[6].id='near_future';}),
        changed('case-aliased mod',v=>{v.mods[0].id='magiclib';}),
        changed('extra mod field',v=>{v.mods[0].trusted=true;}),
        changed('mod version coercion',v=>{v.mods[6].version=0.1;}),
        ...[true,'false',0,null].map(compressed=>changed('compression '+String(compressed),v=>{v.save.compressed=compressed;})),
        changed('native-created claim',v=>{v.save.nativeCreatedProof=true;}),
        ...['artifactReuse','staging','seed','launch','native'].map(name=>changed('authority '+name,v=>{v.authority[name]=true;})),
        changed('coerced false authority',v=>{v.authority.native='false';}),
        changed('extra issuer authority',v=>{v.authority.issuer='/root';}),
        changed('missing false declaration',v=>{delete v.authority.seed;}),
        changed('null host',v=>{v.host=null;}),
        changed('array authority',v=>{v.authority=[];}),
        ...[
            ['root duplicate',raw.replace('"schemaVersion":1','"schemaVersion":1,"schemaVersion":1')],
            ['escaped duplicate',raw.replace('"schemaVersion":1','"schemaVersion":1,"\\u0073chemaVersion":1')],
            ['case alias',raw.replace('"schemaVersion":1','"schemaVersion":1,"SchemaVersion":1')],
            ['nested duplicate',raw.replace('"bytes":1','"bytes":1,"bytes":1')],
            ['nested escaped duplicate',raw.replace('"compressed":false','"compressed":false,"\\u0063ompressed":false')],
            ['nested case alias',raw.replace('"native":false','"native":false,"Native":false')],
            ['mod duplicate field',raw.replace('"id":"MagicLib"','"id":"MagicLib","id":"MagicLib"')],
            ['trailing comma',raw.slice(0,-1)+',}'],
            ['comment',raw+'// not JSON'],
            ['trailing record',raw+'{}'],
            ['depth bound','['.repeat(34)+'0'+']'.repeat(34)],
            ['array root','[]'],['null root','null'],['empty input',''],
        ].map(([name,text])=>({name,bytes:Buffer.from(text),accepted:false})),
        {name:'oversized JSON',bytes:Buffer.alloc(16_385,32),accepted:false},
        {name:'invalid UTF8',bytes:Buffer.from([0xff,0xff]),accepted:false},
        {name:'UTF8 byte bound',bytes:Buffer.from('é'.repeat(8193)),accepted:false},
        {name:'two BOMs',bytes:Buffer.concat([Buffer.from([0xef,0xbb,0xbf,0xef,0xbb,0xbf]),valid]),accepted:false},
        changed('RC8 embedded NUL in profile', v => { v.profile += '\u0000'; }),
        changed('RC8 soft hyphen in mod version', v => { v.mods[0].version += '\u00ad'; }),
        rc10Refusal('RC10 embedded NUL in game version', v => { v.gameVersion = '0.98.5a-\u0000RC10'; }),
        rc10Refusal('RC10 soft hyphen in dependency', v => { v.mods[1].dependencies[0] += '\u00ad'; }),
        ...rc10Cases(),
    ];
}

/** @param {string} profile */
function expectedResult(profile) {
    return {schemaVersion:1,kind:'NEUTRAL_ACK32_VALIDATION_ONLY_V1',profile,
        validationOnly:true,artifactTrust:'UNESTABLISHED',artifactReuseAdmitted:false,
        runtimeAssetsCopied:false,stagingAdmitted:false,seedCreated:false,nativeCreatedProof:false,
        launchAdmitted:false,nativeAuthority:false,nativeAcceptance:'UNPROVED'};
}

test('structural positives never establish artifact trust, creation, staging or native authority',()=>{
    for (const fixture of [metadata(), rc10Metadata()]) {
        const input = encode(fixture);
        const before = Buffer.from(input);
        const result = validateNeutralAdmissionMetadata(input);
        assert.deepEqual(input, before);
        assert.deepEqual(result, expectedResult(fixture.profile));
        assert.equal(Object.isFrozen(result), true);
        assert.throws(() => validateNeutralAdmissionMetadata(encode(result)), 'result cannot be replayed as input');
    }
});

test('closed metadata rejects legacy/mixed shapes, path/size/type drift and authority claims',()=>{
    for(const row of cases()) {
        if(row.accepted)assert.deepEqual(validateNeutralAdmissionMetadata(row.bytes),
            expectedResult(row.expectedProfile ?? neutralProfile),row.name);
        else assert.throws(()=>validateNeutralAdmissionMetadata(row.bytes),row.name);
    }
    // An already-parsed object has lost duplicate-key custody and must not be accepted.
    assert.throws(()=>validateNeutralAdmissionMetadata(/** @type {any} */ (metadata())),/byte bound/);
});

test('PowerShell in-memory reader matches the same synthetic acceptance decisions and false result',()=>{
    const path=fileURLToPath(new URL('./neutral-admission.ps1',import.meta.url));
    const quote=path.replaceAll("'","''");
    const script=`$ErrorActionPreference='Stop'; . '${quote}'; $utf8=[Text.UTF8Encoding]::new($false,$true); `+
        `foreach($line in [Console]::In.ReadToEnd().Split([char]10,[StringSplitOptions]::RemoveEmptyEntries)){ `+
        `try { $text=$utf8.GetString([Convert]::FromBase64String($line.Substring(4))); $value=Test-NeutralAdmissionMetadata -Json $text; `+
        `@{accepted=$true;result=$value}|ConvertTo-Json -Depth 6 -Compress } `+
        `catch { @{accepted=$false}|ConvertTo-Json -Compress } }`;
    const rows=cases();
    const result=spawnSync(process.env.NF_TEST_POWERSHELL??'pwsh',['-NoProfile','-NonInteractive','-Command',script],
        {cwd:fileURLToPath(new URL('../../../',import.meta.url)),encoding:'utf8',timeout:15_000,maxBuffer:2*1024*1024,
            input:rows.map(row=>'b64:'+row.bytes.toString('base64')).join('\n')+'\n'});
    assert.equal(result.error,undefined,'owned parity command must close: '+result.error?.message);
    assert.equal(result.status,0,result.stderr);
    const actual=result.stdout.trim().split(/\r?\n/).map(line=>JSON.parse(line));
    assert.equal(actual.length,rows.length,'one terminal result per synthetic input');
    for(const [index,row] of rows.entries()) {
        assert.equal(actual[index].accepted,row.accepted,row.name);
        if(row.accepted)assert.deepEqual(actual[index].result,
            expectedResult(row.expectedProfile ?? neutralProfile),row.name);
    }
});
