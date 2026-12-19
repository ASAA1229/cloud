/**
 * Drives a running ASAA Cloud service through the generated TypeScript SDK. SdkClientIT starts the service and runs
 * this with ASAA_CLOUD_URL and ASAA_CLOUD_TOKEN_PREFIX (a test-only token format the test's decoder accepts).
 * Exits non-zero on the first failed expectation.
 */
import {
    Configuration, PlatformApi, ProvisioningApi, ResponseError, TenancyApi,
    type OperationView, type Problem,
} from './index.js';

const baseUrl = required('ASAA_CLOUD_URL');
const tokenPrefix = required('ASAA_CLOUD_TOKEN_PREFIX');

function required(name: string): string {
    const value = process.env[name];
    if (!value) {
        throw new Error(`${name} is not set`);
    }
    return value;
}

function check(condition: unknown, message: string): asserts condition {
    if (!condition) {
        throw new Error(`Expectation failed: ${message}`);
    }
}

function unique(prefix: string): string {
    return `${prefix}-${crypto.randomUUID().slice(0, 8)}`;
}

/** As an application would configure the SDK: base URL and a bearer token provider. */
function config(subject?: string): Configuration {
    return new Configuration({
        basePath: baseUrl,
        accessToken: subject ? async () => tokenPrefix + subject : undefined,
    });
}

async function failure(call: Promise<unknown>): Promise<{ status: number; contentType: string; problem: Problem }> {
    try {
        await call;
    } catch (e) {
        check(e instanceof ResponseError, `expected a ResponseError, got ${e}`);
        const contentType = e.response.headers.get('content-type') ?? '';
        const text = await e.response.text();
        return { status: e.response.status, contentType, problem: text ? JSON.parse(text) as Problem : {} };
    }
    throw new Error('Expected the call to fail');
}

async function main(): Promise<void> {
    const overview = await new PlatformApi(config()).getPlatformOverview();
    check(overview['platform'] === 'ASAA Cloud', 'public overview names the platform');

    const anonymous = await failure(new TenancyApi(config()).getMe());
    check(anonymous.status === 401, `anonymous getMe is 401, got ${anonymous.status}`);

    const alice = unique('ts-alice');
    const tenancy = new TenancyApi(config(alice));
    const provisioning = new ProvisioningApi(config(alice));
    const me = await tenancy.getMe();
    check(me.email === `${alice}@example.test`, 'getMe returns the signed-in user');

    const org = await tenancy.createOrganization({ createRequest: { slug: unique('ts-org'), name: 'TS org' } });
    check(org.role === 'OWNER', 'creator owns the organization');
    const project = await tenancy.createProject({
        organizationId: org.id!, createRequest: { slug: unique('ts-prj'), name: 'TS project' },
    });

    const created = await provisioning.createResource({
        organizationId: org.id!, projectId: project.id!, idempotencyKey: crypto.randomUUID(),
        createResourceRequest: { type: 'compute.vm', name: unique('ts-vm'), spec: { image: 'debian-13', vcpus: 2 } },
    });
    check(created.activeOperation?.id, 'create returns the queued operation');

    let operation: OperationView | undefined;
    for (let i = 0; i < 100; i++) {
        operation = await provisioning.getOperation({ organizationId: org.id!, operationId: created.activeOperation!.id! });
        if (operation.state === 'SUCCEEDED' || operation.state === 'FAILED') {
            break;
        }
        await new Promise(resolve => setTimeout(resolve, 100));
    }
    check(operation?.state === 'SUCCEEDED', `create operation succeeds, last state ${operation?.state}`);
    check(operation.createdAt instanceof Date, 'timestamps are parsed into Date objects');
    const active = await provisioning.getResource({ organizationId: org.id!, projectId: project.id!, resourceId: created.id! });
    check(active.state === 'ACTIVE' && active.simulated === true, 'resource is active on the simulator');

    const outsider = await failure(new TenancyApi(config(unique('ts-mallory'))).getOrganization({ organizationId: org.id! }));
    check(outsider.status === 404, `outsider gets 404, got ${outsider.status}`);
    check(outsider.contentType.startsWith('application/problem+json'), 'errors are problem+json');
    check(outsider.problem.status === 404, 'problem body carries the status');

    console.log('TypeScript SDK smoke: OK');
}

main().catch(error => {
    console.error(error);
    process.exit(1);
});
