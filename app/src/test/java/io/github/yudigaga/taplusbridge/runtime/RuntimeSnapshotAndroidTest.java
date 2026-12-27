package io.github.yudigaga.taplusbridge.runtime;

import android.content.Context;
import android.content.SharedPreferences;
import io.github.yudigaga.taplusbridge.config.ConfigStore;
import io.github.yudigaga.taplusbridge.config.AppPolicies;
import io.github.yudigaga.taplusbridge.config.AppPolicies.Overrides;
import io.github.yudigaga.taplusbridge.browser.BrowserStore;
import io.github.yudigaga.taplusbridge.config.DragSettings;
import io.github.yudigaga.taplusbridge.config.RecognitionChannels;
import io.github.yudigaga.taplusbridge.config.SourceScopePolicy;
import io.github.yudigaga.taplusbridge.rules.RuleRepository;
import java.io.File;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Set;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,manifest=Config.NONE)
public final class RuntimeSnapshotAndroidTest {


    private Context context;private SharedPreferences framework;private ConfigStore config;
    @Before public void setup(){
        context=RuntimeEnvironment.getApplication();
        for(String name:List.of("config",RuleRepository.PREFS,"framework_snapshot_test"))context.getSharedPreferences(name,0).edit().clear().commit();
        config=new ConfigStore(context);framework=context.getSharedPreferences("framework_snapshot_test",0);
        new RuleRepository(context).saveManualRule(-1,"com.tencent.mm","https://configured.example/path?private=not-retained","com.example.reader","none","do not share private note");
    }
    @Test public void sharedSnapshotContainsSystemConfigurationWithoutRoutingData(){
        String raw=RuntimeSnapshot.from(context);RuntimeSnapshot snapshot=RuntimeSnapshot.parse(raw);
        assertFalse(snapshot.scopeCapture);
        assertFalse(snapshot.scopeLinkProbe);
        assertTrue(snapshot.usable());assertFalse(raw.contains("configured.example"));assertFalse(raw.contains("\"rules\""));
        assertFalse(raw.contains("path?"));assertFalse(raw.contains("not-retained"));assertFalse(raw.contains("private note"));
    }
    @Test public void frameworkValueColdReloadDoesNotNeedModulePrivatePreferences()throws Exception {
        String raw=RuntimeSnapshot.from(context);RuntimePublisher.store(framework,raw);
        File file=new File(context.getApplicationInfo().dataDir,"shared_prefs/framework_snapshot_test.xml");assertTrue(file.isFile());
        var constructor=Class.forName("android.app.SharedPreferencesImpl").getDeclaredConstructor(File.class,int.class);constructor.setAccessible(true);
        SharedPreferences cold=(SharedPreferences)constructor.newInstance(file,0);
        context.getSharedPreferences("config",0).edit().clear().commit();context.getSharedPreferences(RuleRepository.PREFS,0).edit().clear().commit();
        RuntimeSnapshot restored=RuntimeSnapshot.parse(cold.getString(RuntimeSnapshot.KEY,null));
        assertEquals(RuntimeSnapshot.parse(raw).identity,restored.identity);assertEquals(RuntimeSnapshot.parse(raw).drag.toJson(),restored.drag.toJson());
    }
    @Test public void systemSwitchChangesReplaceTheWholeConfigurationIdentity(){
        RuntimeSnapshot before=RuntimeSnapshot.parse(RuntimeSnapshot.from(context));config.setCaptureEnabled(false);
        RuntimeSnapshot after=RuntimeSnapshot.parse(RuntimeSnapshot.from(context));assertNotEquals(before.identity,after.identity);assertFalse(after.capture);
        RuntimePublisher.store(framework,after.encode());assertEquals(after.identity,RuntimeSnapshot.parse(framework.getString(RuntimeSnapshot.KEY,null)).identity);
    }

    @Test public void unchangedRoutingInputsReuseTheirDigestAndEveryRouteChangeInvalidatesIt() throws Exception {
        var identity = RuntimeSnapshot.class.getDeclaredMethod("routingIdentity", Context.class, ConfigStore.class);
        identity.setAccessible(true);
        String before = (String) identity.invoke(null, context, config);
        for (int i = 0; i < 25; i++)
            assertSame("Polling must not re-encode and re-hash unchanged rules", before, identity.invoke(null, context, config));
        config.setRecognitionChannel(RecognitionChannels.Channel.ASSIST, false);
        assertSame("Recognition switches do not change routing", before, identity.invoke(null, context, config));
        assertFalse(RuntimeSnapshot.parse(RuntimeSnapshot.from(context)).channels.enabled(RecognitionChannels.Channel.ASSIST));
        config.setNativeEnabled(false);
        String nativeOff = (String) identity.invoke(null, context, config);
        assertNotEquals(before, nativeOff);
        config.setCloudLinkHandoffEnabled(false);
        String cloudOff = (String) identity.invoke(null, context, config);
        assertNotEquals(nativeOff, cloudOff);
        new RuleRepository(context).saveManualRule(-1, "", "fresh.example", "com.example.other", "none", "");
        String changed = (String) identity.invoke(null, context, config);
        assertNotEquals(cloudOff, changed);
        assertSame(changed, identity.invoke(null, context, config));
    }
    @Test public void wrongUserSchemaAndCorruptValueAreRejected(){
        String raw=RuntimeSnapshot.from(context);
        for(String invalid:List.of("invalid",raw.replace("\"user\":0","\"user\":10"),raw.replace("\"schema\":"+RuntimeSnapshot.SCHEMA,"\"schema\":99")))
            assertThrows(IllegalArgumentException.class,()->RuntimeSnapshot.parse(invalid));
    }
    @Test public void cannotClaimSuccessfulPublicationWhenFrameworkCommitFails(){
        SharedPreferences failure=(SharedPreferences)Proxy.newProxyInstance(SharedPreferences.class.getClassLoader(),new Class<?>[]{SharedPreferences.class},(proxy,method,args)->{
            if(!"edit".equals(method.getName()))return method.invoke(framework,args);
            var edit=framework.edit();
            return Proxy.newProxyInstance(SharedPreferences.Editor.class.getClassLoader(),new Class<?>[]{SharedPreferences.Editor.class},(editor,operation,input)->{
                if("commit".equals(operation.getName()))return false;
                Object value=operation.invoke(edit,input);return value instanceof SharedPreferences.Editor?editor:value;
            });
        });
        assertThrows(IllegalStateException.class,()->RuntimePublisher.store(failure,RuntimeSnapshot.from(context)));
    }
    @Test public void failedRemoteCommitCannotSuppressRetryWhenItsLocalCacheAlreadyMatches(){
        config.setScopeLinkProbeEnabled(true);String on=RuntimeSnapshot.from(context);
        config.setDragSettings(config.getDragSettings(),false);String off=RuntimeSnapshot.from(context);
        String[] cached={on},durable={on};int[] commits={0};
        SharedPreferences optimistic=(SharedPreferences)Proxy.newProxyInstance(SharedPreferences.class.getClassLoader(),new Class<?>[]{SharedPreferences.class},(proxy,method,args)->{
            if("getString".equals(method.getName())){assertEquals(RuntimeSnapshot.KEY,args[0]);return cached[0];}
            if(!"edit".equals(method.getName()))return method.invoke(framework,args);
            String[] pending={null};
            return Proxy.newProxyInstance(SharedPreferences.Editor.class.getClassLoader(),new Class<?>[]{SharedPreferences.Editor.class},(editor,operation,input)->{
                if("putString".equals(operation.getName())){assertEquals(RuntimeSnapshot.KEY,input[0]);pending[0]=(String)input[1];return editor;}
                if("commit".equals(operation.getName())){
                    // libxposed updates the local cache before its framework Binder call can fail.
                    cached[0]=pending[0];commits[0]++;
                    if(commits[0]==1)return false;
                    durable[0]=pending[0];return true;
                }
                throw new UnsupportedOperationException(operation.getName());
            });
        });
        assertThrows(IllegalStateException.class,()->RuntimePublisher.store(optimistic,off));
        assertEquals(off,cached[0]);assertEquals(on,durable[0]);assertEquals(1,commits[0]);
        assertTrue(RuntimeSnapshot.parse(durable[0]).scopeLinkProbe);
        RuntimePublisher.store(optimistic,off);
        assertEquals("Retry must reach framework storage despite an already updated local cache",2,commits[0]);
        assertEquals(off,durable[0]);assertFalse(RuntimeSnapshot.parse(durable[0]).scopeLinkProbe);
        RuntimePublisher.store(optimistic,off);
        assertEquals("Each explicit publication must commit instead of trusting the cached value",3,commits[0]);
    }
    @Test public void disabledSupplementalTapSurvivesPrivatePreferenceColdReloadAndSnapshotEncoding()throws Exception {
        config.setScopeLinkProbeEnabled(true);config.setDragSettings(config.getDragSettings(),false);
        File file=new File(context.getApplicationInfo().dataDir,"shared_prefs/config.xml");assertTrue(file.isFile());
        var constructor=Class.forName("android.app.SharedPreferencesImpl").getDeclaredConstructor(File.class,int.class);constructor.setAccessible(true);
        SharedPreferences cold=(SharedPreferences)constructor.newInstance(file,0);
        assertTrue(cold.contains(ConfigStore.SCOPE_LINK_PROBE_KEY));assertFalse(cold.getBoolean(ConfigStore.SCOPE_LINK_PROBE_KEY,true));
        Context coldContext=new android.content.ContextWrapper(context){
            @Override public Context getApplicationContext(){return this;}
            @Override public SharedPreferences getSharedPreferences(String name,int mode){return "config".equals(name)?cold:super.getSharedPreferences(name,mode);}
        };
        assertFalse(new ConfigStore(coldContext).scopeLinkProbeEnabled());
        String raw=RuntimeSnapshot.from(coldContext);
        assertEquals(Boolean.FALSE,new JSONObject(raw).get(ConfigStore.SCOPE_LINK_PROBE_KEY));
        assertFalse(RuntimeSnapshot.parse(raw).scopeLinkProbe);
    }
    @Test public void selectedSourcePolicyIsIncludedInFrameworkSnapshotAndItsIdentity(){
        RuntimeSnapshot before=RuntimeSnapshot.parse(RuntimeSnapshot.from(context));assertFalse(before.sourceScope.managed);
        config.saveSourceScope(SourceScopePolicy.Mode.WHITELIST,Set.of("com.example.blocked"),Set.of("com.example.allowed"));
        RuntimeSnapshot saved=RuntimeSnapshot.parse(RuntimeSnapshot.from(context));
        assertTrue(saved.sourceScope.managed);assertTrue(saved.sourceScope.allows("com.example.allowed"));
        assertFalse(saved.sourceScope.allows("com.example.blocked"));assertNotEquals(before.identity,saved.identity);
        RuntimePublisher.store(framework,saved.encode());context.getSharedPreferences("config",0).edit().clear().commit();
        RuntimeSnapshot restored=RuntimeSnapshot.parse(framework.getString(RuntimeSnapshot.KEY,null));
        assertEquals(saved.identity,restored.identity);assertEquals(Set.of("com.example.blocked"),restored.sourceScope.blacklist);
    }
    @Test public void legacySchemaOneRemainsUnmanagedAndExactFieldCountIsEnforced()throws Exception {
        JSONObject legacy=legacyConfiguration();legacy.remove(SourceScopePolicy.KEY);
        legacy.remove(ConfigStore.CLOUD_LINK_HANDOFF_KEY);
        legacy.remove(DragSettings.KEY);
        legacy.remove(RecognitionChannels.KEY);
        legacy.remove(ConfigStore.SCOPE_CAPTURE_KEY);legacy.remove(ConfigStore.SCOPE_LINK_PROBE_KEY);legacy.put("schema",1);
        RuntimeSnapshot old=RuntimeSnapshot.parse(legacy.toString());assertFalse(old.sourceScope.managed);assertTrue(old.usable());assertFalse(old.scopeCapture);
        assertFalse(old.scopeLinkProbe);
        assertThrows(IllegalArgumentException.class,()->RuntimeSnapshot.parse(new JSONObject(legacy.toString()).put(SourceScopePolicy.KEY,new JSONObject(SourceScopePolicy.unmanaged().encode())).toString()));
        assertThrows(IllegalArgumentException.class,()->RuntimeSnapshot.parse(new JSONObject(legacy.toString()).put("schema",2).toString()));
    }
    @Test public void currentSchemaRejectsMalformedSourcePolicyRatherThanLosingItsRestrictions()throws Exception {
        String raw=RuntimeSnapshot.from(context);
        for(Object policy:List.of("invalid",new JSONObject(SourceScopePolicy.unmanaged().encode()).put("mode","UNKNOWN"),false,JSONObject.NULL)) {
            String invalid=new JSONObject(raw).put(SourceScopePolicy.KEY,policy).toString();
            assertThrows(IllegalArgumentException.class,()->RuntimeSnapshot.parse(invalid));
        }
        JSONObject missing=new JSONObject(raw);missing.remove(SourceScopePolicy.KEY);
        assertThrows(IllegalArgumentException.class,()->RuntimeSnapshot.parse(missing.toString()));
        assertThrows(IllegalArgumentException.class,()->RuntimeSnapshot.parse(new JSONObject(raw).put("extra",true).toString()));
        assertThrows(IllegalArgumentException.class,()->RuntimeSnapshot.parse(new JSONObject(raw).put("schema","2").toString()));
    }
    @Test public void currentSchemaCanReadAStringPolicyWithoutChangingItsMeaning()throws Exception {
        SourceScopePolicy policy=SourceScopePolicy.of(SourceScopePolicy.Mode.WHITELIST,Set.of(),Set.of());
        String raw=new JSONObject(RuntimeSnapshot.from(context)).put(SourceScopePolicy.KEY,policy.encode()).toString();
        RuntimeSnapshot parsed=RuntimeSnapshot.parse(raw);assertTrue(parsed.sourceScope.managed);assertFalse(parsed.sourceScope.allows("com.example.any"));
    }

    @Test public void legacySchemaTwoRetainsItsScopeButNeverEnablesTheNewFallback()throws Exception {
        assertTrue(config.saveSourceScope(SourceScopePolicy.Mode.WHITELIST,Set.of("com.example.blocked"),Set.of("com.example.allowed"),true));
        JSONObject legacy=legacyConfiguration();legacy.put("schema",2);legacy.remove(ConfigStore.SCOPE_CAPTURE_KEY);
        legacy.remove(ConfigStore.CLOUD_LINK_HANDOFF_KEY);
        legacy.remove(DragSettings.KEY);
        legacy.remove(RecognitionChannels.KEY);
        legacy.remove(ConfigStore.SCOPE_LINK_PROBE_KEY);
        assertEquals(11,legacy.length());RuntimeSnapshot parsed=RuntimeSnapshot.parse(legacy.toString());
        assertTrue(parsed.sourceScope.managed);assertFalse(parsed.scopeCapture);
        assertFalse(parsed.scopeLinkProbe);
        assertEquals(Set.of("com.example.allowed"),parsed.sourceScope.whitelist);
        assertTrue(parsed.sourceScope.allows("com.example.allowed"));
        assertThrows(IllegalArgumentException.class,()->RuntimeSnapshot.parse(new JSONObject(legacy.toString()).put(ConfigStore.SCOPE_CAPTURE_KEY,true).toString()));
        assertThrows(IllegalArgumentException.class,()->RuntimeSnapshot.parse(new JSONObject(legacy.toString()).put("schema",3).toString()));
    }

    @Test public void schemaThreeRequiresAnExplicitStrictBooleanFallbackAndExactlyTwelveFields()throws Exception {
        JSONObject legacy=legacyConfiguration();legacy.put("schema",3);legacy.remove(ConfigStore.SCOPE_LINK_PROBE_KEY);
        legacy.remove(ConfigStore.CLOUD_LINK_HANDOFF_KEY);
        legacy.remove(DragSettings.KEY);
        legacy.remove(RecognitionChannels.KEY);
        String raw=legacy.toString();assertEquals(12,new JSONObject(raw).length());
        for(Object invalid:List.of("true",1,JSONObject.NULL,new JSONObject())) {
            String changed=new JSONObject(raw).put(ConfigStore.SCOPE_CAPTURE_KEY,invalid).toString();
            assertThrows(IllegalArgumentException.class,()->RuntimeSnapshot.parse(changed));
        }
        JSONObject missing=new JSONObject(raw);missing.remove(ConfigStore.SCOPE_CAPTURE_KEY);
        assertThrows(IllegalArgumentException.class,()->RuntimeSnapshot.parse(missing.toString()));
        assertThrows(IllegalArgumentException.class,()->RuntimeSnapshot.parse(new JSONObject(raw).put("unexpected",false).toString()));
    }

    @Test public void fallbackRequiresExplicitOptInAndDisablingItChangesTheSharedIdentity() {
        RuntimeSnapshot before=RuntimeSnapshot.parse(RuntimeSnapshot.from(context));assertFalse(before.scopeCapture);
        assertTrue(config.saveSourceScope(SourceScopePolicy.Mode.BLACKLIST,Set.of(),Set.of(),true));
        RuntimeSnapshot on=RuntimeSnapshot.parse(RuntimeSnapshot.from(context));assertTrue(on.scopeCapture);
        assertTrue(config.saveSourceScope(SourceScopePolicy.Mode.BLACKLIST,Set.of(),Set.of(),false));
        RuntimeSnapshot off=RuntimeSnapshot.parse(RuntimeSnapshot.from(context));assertFalse(off.scopeCapture);
        assertEquals(on.sourceScope.encode(),off.sourceScope.encode());assertNotEquals(on.identity,off.identity);
        RuntimePublisher.store(framework,off.encode());
        assertFalse(RuntimeSnapshot.parse(framework.getString(RuntimeSnapshot.KEY,null)).scopeCapture);
    }

    @Test public void schemaThreeRetainsScreenshotChoiceButCannotEnableTheNewAutomaticLinkProbe()throws Exception {
        assertTrue(config.saveSourceScope(SourceScopePolicy.Mode.BLACKLIST,Set.of(),Set.of(),true,true));
        JSONObject legacy=legacyConfiguration();legacy.put("schema",3);legacy.remove(ConfigStore.SCOPE_LINK_PROBE_KEY);
        legacy.remove(ConfigStore.CLOUD_LINK_HANDOFF_KEY);
        legacy.remove(DragSettings.KEY);
        legacy.remove(RecognitionChannels.KEY);
        RuntimeSnapshot parsed=RuntimeSnapshot.parse(legacy.toString());
        assertTrue(parsed.sourceScope.managed);assertTrue(parsed.scopeCapture);assertFalse(parsed.scopeLinkProbe);
        assertThrows(IllegalArgumentException.class,()->RuntimeSnapshot.parse(new JSONObject(legacy.toString()).put(ConfigStore.SCOPE_LINK_PROBE_KEY,true).toString()));
    }

    @Test public void schemaFourRequiresStrictLinkProbeBooleanAndPreservesIndependentSwitches()throws Exception {
        JSONObject legacy=legacyConfiguration();legacy.put("schema",4);legacy.remove(DragSettings.KEY);
        legacy.remove(ConfigStore.CLOUD_LINK_HANDOFF_KEY);
        legacy.remove(RecognitionChannels.KEY);
        String raw=legacy.toString();assertEquals(13,new JSONObject(raw).length());
        for(Object value:List.of("true",1,JSONObject.NULL,new JSONObject())) {
            String invalid=new JSONObject(raw).put(ConfigStore.SCOPE_LINK_PROBE_KEY,value).toString();
            assertThrows(IllegalArgumentException.class,()->RuntimeSnapshot.parse(invalid));
        }
        JSONObject missing=new JSONObject(raw);missing.remove(ConfigStore.SCOPE_LINK_PROBE_KEY);
        assertThrows(IllegalArgumentException.class,()->RuntimeSnapshot.parse(missing.toString()));
        assertTrue(config.saveSourceScope(SourceScopePolicy.Mode.BLACKLIST,Set.of(),Set.of(),false,true));
        RuntimeSnapshot on=RuntimeSnapshot.parse(RuntimeSnapshot.from(context));assertTrue(on.scopeLinkProbe);assertFalse(on.scopeCapture);
        assertTrue(config.saveSourceScope(SourceScopePolicy.Mode.BLACKLIST,Set.of(),Set.of(),false,false));
        RuntimeSnapshot off=RuntimeSnapshot.parse(RuntimeSnapshot.from(context));assertFalse(off.scopeLinkProbe);
        assertNotEquals(on.identity,off.identity);assertEquals(on.sourceScope.encode(),off.sourceScope.encode());
    }

    @Test public void schemaFiveRoundTripsAllDragChoicesAndShareOrderThroughFrameworkStorage()throws Exception {
        RuntimeSnapshot before=RuntimeSnapshot.parse(RuntimeSnapshot.from(context));assertFalse(before.drag.enabled);
        config.setDragSettings(new DragSettings(true,"rules","browser","copy","none",true,
                List.of("com.example.second/.Share","com.example.first/.Share")));
        JSONObject legacy=legacyConfiguration().put("schema",5);legacy.remove(RecognitionChannels.KEY);
        legacy.remove(ConfigStore.CLOUD_LINK_HANDOFF_KEY);
        String raw=legacy.toString();assertEquals(14,new JSONObject(raw).length());
        assertEquals(5,new JSONObject(raw).getInt("schema"));
        RuntimeSnapshot selected=RuntimeSnapshot.parse(raw);
        assertTrue(selected.drag.enabled);assertTrue(selected.drag.shareOnlySelected);
        assertEquals("rules",selected.drag.up);assertEquals("browser",selected.drag.down);
        assertEquals("copy",selected.drag.left);assertEquals("none",selected.drag.right);
        assertEquals(List.of("com.example.second/com.example.second.Share","com.example.first/com.example.first.Share"),selected.drag.shareTargets);
        assertNotEquals(before.identity,selected.identity);
        RuntimePublisher.store(framework,raw);context.getSharedPreferences("config",0).edit().clear().commit();
        RuntimeSnapshot restored=RuntimeSnapshot.parse(framework.getString(RuntimeSnapshot.KEY,null));
        assertEquals(selected.drag.toJson(),restored.drag.toJson());assertEquals(selected.identity,restored.identity);
    }

    @Test public void schemaFourCannotImplicitlyEnableDragOrCarryUnversionedDragSettings()throws Exception {
        config.setDragSettings(new DragSettings(true,"share","share","share","share",true,List.of()));
        JSONObject legacy=legacyConfiguration();legacy.put("schema",4);legacy.remove(DragSettings.KEY);
        legacy.remove(ConfigStore.CLOUD_LINK_HANDOFF_KEY);
        legacy.remove(RecognitionChannels.KEY);
        assertEquals(13,legacy.length());
        RuntimeSnapshot old=RuntimeSnapshot.parse(legacy.toString());
        assertFalse(old.drag.enabled);assertEquals(DragSettings.defaults().toJson(),old.drag.toJson());
        assertThrows(IllegalArgumentException.class,()->RuntimeSnapshot.parse(
                new JSONObject(legacy.toString()).put(DragSettings.KEY,new JSONObject(config.getDragSettings().toJson())).toString()));
        assertThrows(IllegalArgumentException.class,()->RuntimeSnapshot.parse(new JSONObject(legacy.toString()).put("schema",5).toString()));
    }

    @Test public void schemaFiveRejectsUnknownDragActionsFieldsTypesAndMissingConfiguration()throws Exception {
        JSONObject legacy=legacyConfiguration().put("schema",5);legacy.remove(RecognitionChannels.KEY);
        legacy.remove(ConfigStore.CLOUD_LINK_HANDOFF_KEY);
        String raw=legacy.toString();
        for(String direction:DragSettings.DIRECTIONS) {
            JSONObject drag=new JSONObject(DragSettings.defaults().toJson()).put(direction,"run_shell");
            String invalid=new JSONObject(raw).put(DragSettings.KEY,drag).toString();
            assertThrows(IllegalArgumentException.class,()->RuntimeSnapshot.parse(invalid));
        }
        for(Object value:List.of("invalid",false,JSONObject.NULL,
                new JSONObject(DragSettings.defaults().toJson()).put("unexpected",true),
                new JSONObject(DragSettings.defaults().toJson()).put("enabled","true"))) {
            String invalid=new JSONObject(raw).put(DragSettings.KEY,value).toString();
            assertThrows(IllegalArgumentException.class,()->RuntimeSnapshot.parse(invalid));
        }
        JSONObject missing=new JSONObject(raw);missing.remove(DragSettings.KEY);
        assertThrows(IllegalArgumentException.class,()->RuntimeSnapshot.parse(missing.toString()));
        assertThrows(IllegalArgumentException.class,()->RuntimeSnapshot.parse(new JSONObject(raw).put("unexpected",false).toString()));
        missing.put("unexpected",false);assertEquals(14,missing.length());
        assertThrows(IllegalArgumentException.class,()->RuntimeSnapshot.parse(missing.toString()));
    }
    private void assertRoutingIdentityChanges(Runnable change) {
        String before=RuntimeSnapshot.parse(RuntimeSnapshot.from(context)).identity;
        change.run();
        assertNotEquals(before,RuntimeSnapshot.parse(RuntimeSnapshot.from(context)).identity);
    }
    @Test public void ordinaryTicketIdentityStillTracksNativeCloudAndThawModeChoices() {
        assertRoutingIdentityChanges(()->config.setNativeEnabled(false));
        assertRoutingIdentityChanges(()->config.setCloudLinkHandoffEnabled(false));
        assertRoutingIdentityChanges(()->config.setMode(io.github.yudigaga.taplusbridge.thaw.ThawEngine.Mode.SHIZUKU));
    }
    @Test public void ordinaryTicketIdentityStillTracksRuleEditsAndTargetSwitches() {
        RuleRepository rules=new RuleRepository(context);
        assertRoutingIdentityChanges(()->rules.saveManualRule(-1,"*","another.example","com.example.other","none","private note"));
        assertRoutingIdentityChanges(()->rules.setTargetEnabled("com.example.other",false));
    }
    @Test public void routingFingerprintKeepsRuleContentAndNotesOutOfFrameworkStorage() throws Exception {
        JSONObject data=new JSONObject(RuntimeSnapshot.from(context));
        assertTrue("Snapshot must contain only an opaque routing fingerprint",data.optString("routing_identity").matches("[0-9a-f]{64}"));
        assertFalse(data.toString().contains("configured.example"));assertFalse(data.toString().contains("private note"));
        for(Object damaged:List.of("",false,JSONObject.NULL,"a".repeat(63),"A".repeat(64))) {
            String invalid=new JSONObject(data.toString()).put("routing_identity",damaged).toString();
            assertThrows(IllegalArgumentException.class,()->RuntimeSnapshot.parse(invalid));
        }
    }
    private JSONObject legacyConfiguration() throws Exception {
        JSONObject data=new JSONObject(RuntimeSnapshot.from(context));data.remove("routing_identity");
        data.remove(AppPolicies.KEY);
        return data.put("schema",7)
                .put("native",true).put("independent",false).put("mode","ROOT")
                .put("rules",new org.json.JSONArray()).put(ConfigStore.CLOUD_LINK_HANDOFF_KEY,true);
    }
    @Test public void appDirectionsOverrideOnlySelectedSidesAndInheritFutureGlobalChanges() {
        String source = "com.example.reader";
        config.setDragSettings(new DragSettings(true,"portal","share","lens","translate",false,List.of()));
        var before = RuntimeSnapshot.current(context);
        config.setAppPolicies(AppPolicies.empty().with(source,new Overrides(null,null,null,null,
                java.util.Map.of("up","copy_clean","left","none"))));
        var current = RuntimeSnapshot.parse(RuntimeSnapshot.from(context));
        assertNotEquals(before.identity,current.identity);
        assertEquals("copy_clean", current.dragFor(source).action("up"));
        assertEquals("none", current.dragFor(source).action("left"));
        assertEquals("share", current.dragFor(source).action("down"));
        assertEquals("portal", current.dragFor("com.example.other").action("up"));
        config.setDragSettings(new DragSettings(true,"rules","browser","lens","copy",false,List.of()));
        assertEquals("browser",config.getDragSettings(source).action("down"));
        assertEquals("copy_clean",config.getDragSettings(source).action("up"));
        assertEquals("rules",config.getDragSettings(null).action("up"));
        assertThrows(IllegalArgumentException.class,()->new Overrides(null,null,null,null,java.util.Map.of("up","invalid")));
        assertThrows(IllegalArgumentException.class,()->new Overrides(null,null,null,null,java.util.Map.of("diagonal","copy")));
    }

    @Test public void schemaEightAndPartialOverridesRetainCustomTimingAndIsolateSources() throws Exception {
        config.setDragSettings(new DragSettings(true,"portal","share","lens","translate",false,List.of(),1350,2700));
        String app = "com.example.reader", other = "com.example.other";
        JSONObject old = new JSONObject(RuntimeSnapshot.from(context)).put("schema",8);
        old.remove(AppPolicies.KEY);
        RuntimeSnapshot migrated = RuntimeSnapshot.parse(old.toString());
        assertEquals(1350,migrated.recognitionDelayFor(app));assertEquals(2700,migrated.dragDelayFor(app));
        RuntimeSnapshot original = RuntimeSnapshot.current(context);
        config.setAppPolicies(AppPolicies.empty().with(app,new Overrides(false,true,500,null)));
        RuntimeSnapshot changed = RuntimeSnapshot.parse(RuntimeSnapshot.from(context));
        assertNotEquals(original.identity,changed.identity);
        assertTrue(changed.anyLinkProbe());assertTrue(changed.linkProbeFor(app));assertFalse(changed.linkProbeFor(other));
        assertFalse(changed.channelsFor(app).enabled(RecognitionChannels.Channel.OCR));
        assertTrue(changed.channelsFor(other).enabled(RecognitionChannels.Channel.OCR));
        assertEquals(500,changed.recognitionDelayFor(app));assertEquals(2700,changed.dragDelayFor(app));
        assertEquals(1350,changed.recognitionDelayFor(other));assertEquals(2700,changed.dragDelayFor(other));
        assertFalse(changed.linkProbeFor(null));
        config.setAppPolicies(config.appPolicies().with(app,new Overrides(null,null,null,null)));
        assertEquals(original.identity,RuntimeSnapshot.current(context).identity);
    }
    @Test public void malformedPoliciesCannotEnableExtraSourcesOrInvalidTiming() throws Exception {
        String app = "com.example.reader";
        assertThrows(IllegalArgumentException.class,()->new Overrides(null,null,99,null));
        assertThrows(IllegalArgumentException.class,()->new Overrides(null,null,null,10001));
        assertThrows(IllegalArgumentException.class,()->AppPolicies.empty().with("*",new Overrides(true,null,null,null)));
        config.setAppPolicies(AppPolicies.empty().with(app,new Overrides(false,true,500,null)));
        JSONObject data = new JSONObject(RuntimeSnapshot.from(context));
        JSONObject entries = data.getJSONObject(AppPolicies.KEY).getJSONObject("apps");
        for(Object invalid: List.of("false",1,JSONObject.NULL)) {
            entries.getJSONObject(app).put("linkProbe",invalid);
            assertThrows(IllegalArgumentException.class,()->RuntimeSnapshot.parse(data.toString()));
        }
        data.remove(AppPolicies.KEY);
        assertThrows(IllegalArgumentException.class,()->RuntimeSnapshot.parse(data.toString()));
    }
    @Test public void selectedBrowserInvalidatesExistingChoicesWithoutPublishingItsPackage() {
        BrowserStore browsers = new BrowserStore(context);
        assertRoutingIdentityChanges(()->assertTrue(browsers.save("com.example.privatebrowser")));
        assertFalse(RuntimeSnapshot.from(context).contains("com.example.privatebrowser"));
        assertRoutingIdentityChanges(()->assertTrue(browsers.save("")));
    }
    @Test public void allHistoricalSchemasKeepNormalConfigurationAndIgnoreRemovedRoutingChoices() throws Exception {
        for(int schema=1;schema<=7;schema++) {
            JSONObject old=legacyConfiguration().put("schema",schema);
            if(schema<7)old.remove(ConfigStore.CLOUD_LINK_HANDOFF_KEY);
            if(schema<6)old.remove(RecognitionChannels.KEY);
            if(schema<5)old.remove(DragSettings.KEY);
            if(schema<4)old.remove(ConfigStore.SCOPE_LINK_PROBE_KEY);
            if(schema<3)old.remove(ConfigStore.SCOPE_CAPTURE_KEY);
            if(schema<2)old.remove(SourceScopePolicy.KEY);
            RuntimeSnapshot parsed=RuntimeSnapshot.parse(old.toString());
            assertTrue(parsed.usable());assertTrue(parsed.enabled);assertTrue(parsed.recognition);
        }
    }
}
