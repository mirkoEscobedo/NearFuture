// @ts-check
// In-memory structural preflight only. No paths are opened and no authority is issued.
import {Buffer} from 'node:buffer';
import {neutralProfile,neutralMods,strictJson} from './neutral-recipe.mjs';

const rc10Profile = 'NEUTRAL_ACK32_RC10_SYNTHETIC_V1';
const rc10Game = '0.98.5a-RC10';
const rc10ModVersion = '0.0.0-synthetic-rc10';
const rc10ModDependencies = new Map([
    ['nf_test_rc10_core', []],
    ['nf_test_rc10_content', ['nf_test_rc10_core']],
    ['nf_test_rc10_companion', ['nf_test_rc10_content']],
]);

/** @param {any} valid @param {string} reason */
function requireThat(valid,reason) {
    if(!valid)throw new Error('Neutral metadata refused: '+reason);
}
/** @param {any} value @param {string[]} names */
function closed(value,names) {
    requireThat(value!==null&&typeof value==='object'&&!Array.isArray(value)&&
        Object.keys(value).length===names.length&&names.every(name=>Object.hasOwn(value,name)),
    'closed record required');
}

/** Inspect caller-supplied JSON bytes, never an installation, recipe or native receipt.
 * Even structurally valid metadata is untrusted: hashes and sourceCommit are declarations.
 * Compressed saves are refused, not transformed. Legacy bindings/receipts are not adapted.
 * @param {Buffer} bytes */
export function validateNeutralAdmissionMetadata(bytes) {
    requireThat(Buffer.isBuffer(bytes)&&bytes.length>=2&&bytes.length<=16_384,'JSON byte bound');
    // TextDecoder and the shared recipe parser each strip a leading BOM. This seam
    // permits only one, matching the PowerShell reader without changing that parser.
    requireThat(bytes.subarray(0,6).toString('hex')!=='efbbbfefbbbf','multiple JSON BOMs');
    const value=strictJson(bytes);
    const isRc10 = value?.profile === rc10Profile;
    const fields = ['schemaVersion','kind','profile','gameVersion','protocol','host','mods','save','authority'];
    closed(value,isRc10 ? [...fields,'api','companion'] : fields);
    requireThat(value.schemaVersion===1&&value.kind==='NEUTRAL_ACK32_METADATA_PREFLIGHT_V1'&&
        value.profile===(isRc10 ? rc10Profile : neutralProfile)&&
        value.gameVersion===(isRc10 ? rc10Game : '0.98a-RC8')&&
        value.protocol==='neutral-probe-v1-ack32','metadata profile');
    if (isRc10) {
        closed(value.api, ['kind', 'gameVersion']);
        requireThat(value.api.kind === 'SYNTHETIC_STOCK_API' && value.api.gameVersion === rc10Game,
            'synthetic stock RC10 API declaration');
        closed(value.companion, ['id', 'version', 'gameVersion']);
        requireThat(value.companion.id === 'nf_test_rc10_companion' &&
            value.companion.version === rc10ModVersion && value.companion.gameVersion === rc10Game,
            'synthetic RC10 companion declaration');
    }

    closed(value.host,['path','bytes','sha256','sourceCommit']);
    requireThat(value.host.path==='diagnostic/nf-sidecar.exe','neutral host path');
    requireThat(Number.isSafeInteger(value.host.bytes)&&value.host.bytes>0&&value.host.bytes<=67_108_864&&
        typeof value.host.sha256==='string'&&value.host.sha256.length===64&&/^[a-f0-9]{64}$/.test(value.host.sha256)&&
        typeof value.host.sourceCommit==='string'&&value.host.sourceCommit.length===40&&/^[a-f0-9]{40}$/.test(value.host.sourceCommit),
    'host identity declaration');

    const expected=new Map(Object.entries(neutralMods).map(([id,spec])=>[id,spec.version]));
    expected.set('near_future_probe','0.1.0');
    const modCount = isRc10 ? rc10ModDependencies.size : expected.size;
    requireThat(Array.isArray(value.mods)&&value.mods.length===modCount,'exact profile mod census');
    const seen=new Set();
    for(const mod of value.mods) {
        closed(mod,isRc10 ? ['id','version','dependencies'] : ['id','version']);
        requireThat(typeof mod.id==='string'&&typeof mod.version==='string'&&!seen.has(mod.id),
            'neutral mod identity/version');
        if (isRc10) {
            const dependencies = rc10ModDependencies.get(mod.id);
            requireThat(dependencies && mod.version === rc10ModVersion &&
                Array.isArray(mod.dependencies) && mod.dependencies.length === dependencies.length &&
                dependencies.every((id, index) => id === mod.dependencies[index]),
            'synthetic RC10 mod identity/version/dependencies');
        } else {
            requireThat(expected.get(mod.id)===mod.version,'neutral mod identity/version');
        }
        seen.add(mod.id);
    }
    closed(value.save,['compressed','nativeCreatedProof']);
    requireThat(value.save.compressed===false&&value.save.nativeCreatedProof===false,
        'uncompressed identity-only save declaration');
    const authorityNames=['artifactReuse','staging','seed','launch','native'];
    closed(value.authority,authorityNames);
    requireThat(authorityNames.every(name=>value.authority[name]===false),'no authority claims permitted');

    // This is a validation result, not a receipt, provenance record or launch binding.
    return Object.freeze({schemaVersion:1,kind:'NEUTRAL_ACK32_VALIDATION_ONLY_V1',profile:isRc10 ? rc10Profile : neutralProfile,
        validationOnly:true,artifactTrust:'UNESTABLISHED',artifactReuseAdmitted:false,
        runtimeAssetsCopied:false,stagingAdmitted:false,seedCreated:false,nativeCreatedProof:false,
        launchAdmitted:false,nativeAuthority:false,nativeAcceptance:'UNPROVED'});
}
