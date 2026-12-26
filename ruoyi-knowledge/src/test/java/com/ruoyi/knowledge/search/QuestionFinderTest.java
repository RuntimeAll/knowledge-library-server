package com.ruoyi.knowledge.search;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.domain.KbQuestion;
import com.ruoyi.knowledge.importing.KbCurrentPartProjection;
import com.ruoyi.knowledge.review.KbReviewService;
import com.ruoyi.knowledge.review.ReviewModels.Readiness;
import com.ruoyi.knowledge.service.IKbQuestionService;
import com.ruoyi.knowledge.search.index.SearchIndex;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.dao.QueryTimeoutException;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class QuestionFinderTest {
    private static final JSONObject DATA=JSON.parseObject(QuestionFinderTest.class.getResourceAsStream("/search/oral.json"));
    private static final JSONObject RECORDS=DATA.getJSONObject("records");
    private final IKbQuestionService questions=mock(IKbQuestionService.class);
    private final FindAliases aliases=mock(FindAliases.class);
    private final FindEvidence proof=mock(FindEvidence.class);
    private final SearchIndex index=mock(SearchIndex.class);
    private final KbReviewService reviews=mock(KbReviewService.class);
    private final KbCurrentPartProjection projections=mock(KbCurrentPartProjection.class);
    private final FindQuestionBody bodies=new FindQuestionBody(questions,projections,reviews,proof);
    private final QuestionFinder finder=new QuestionFinder(aliases,bodies,new FindPool(questions,index,proof,aliases),proof);
    private final Map<String,String> labels=new LinkedHashMap<>();

    private final Map<Long,KbQuestion> all=new LinkedHashMap<>();

    QuestionFinderTest() {
        when(proof.batch(any())).thenReturn(proof::read);
        when(reviews.finderQuestions(any())).thenAnswer(call->{
            var rows=new LinkedHashMap<Long,KbQuestion>();
            for (Long id:call.<List<Long>>getArgument(0)) {
                var row=all.get(id);
                if (row!=null && "READY".equals(row.getStatus())) { rows.put(id,row); }
            }
            return rows;
        });
    }

    static Stream<String> cases() {
        return DATA.getJSONArray("cases").toJavaList(JSONObject.class).stream().map(item->item.getString("id"));
    }
    private static List<String> list(JSONObject input,String name) {
        return input.get(name)==null?List.of():input.getJSONArray(name).toJavaList(String.class);
    }
    private static FindEvidence.Facts facts(JSONObject scenario,String key,long revision) {
        var paths=new ArrayList<FindEvidence.Path>();
        boolean withdrawn=false;
        for (String solution:list(scenario,"solutionRows")) {
            var link=DATA.getJSONObject("solutions").getJSONObject(solution);
            if (!key.equals(link.get("target")) || !Long.toString(revision).equals(link.get("revision"))
                    || !link.getBooleanValue("verified") || !link.getBooleanValue("complete")) { continue; }
            if (list(scenario,"withdrawnSolutionIds").contains(solution)) { withdrawn=true; continue; }
            String name=switch (link.getString("main")) {
                case "SIM_COMMON_START" -> "画公共比较线";
                case "SIM_PAIRWISE" -> "逐对比较";
                default -> "其他讲法";
            };
            var methods=new ArrayList<FindEvidence.Method>();
            methods.add(new FindEvidence.Method("S2".equals(solution)?"3":"1",link.getString("main"),name,"MAIN",1,"1"));
            if (!list(link,"aux").isEmpty()) {
                methods.add(new FindEvidence.Method("2","SIM_CHECK","验算","AUX",1,"2"));
            }
            var s=new FindEvidence.Solution(solution,1,methods.stream().map(FindEvidence.Method::name).toList(),methods);
            paths.add(new FindEvidence.Path(s,link.getString("steps")));
        }
        return new FindEvidence.Facts(Set.of(),paths,withdrawn);
    }

    private void prepare(JSONObject input) {
        var simulation=input.getJSONObject("simulate");
        var sim=simulation==null?new JSONObject():simulation;
        var items=new ArrayList<KbQuestion>();

        var hits=new ArrayList<SearchIndex.Hit>();
        for (String k:List.of("A","B","C")) {
            var record=RECORDS.getJSONObject(k);
            long id=record.getLongValue("questionId"), rev=record.getLongValue("contentRevisionId");
            labels.put(""+id,k);
            var q=new KbQuestion();
            q.setId(id);
            q.setSubject("MATH");
            q.setStatus("READY");
            q.setContentRevisionId(rev);
            q.setRowVersion(1L);
            q.setKpIds(List.of(3259L));
            q.setQuestionType("SOLVING");
            q.setContentHash(record.getString("contentHash"));
            if (!list(sim,"missing").contains("difficultyLevel")) { q.setDifficultyLevel(2); }
            var parts=record.getJSONObject("parts");
            var keys=List.of("P1","P2");
            var html=new StringBuilder(record.getString("commonText")).append("<div data-kb-role='group'>");
            boolean inPool=false;
            for (String p:keys) {
                String key=k+"/"+p;
                String piece=parts.getString(p);
                html.append("<div data-item-key='").append(p).append("'>").append(piece).append("</div>");
                when(projections.read(q,p)).thenReturn(new KbCurrentPartProjection.Body(record.getString("commonText"),
                        piece,keys,list(record,"assetIds"),null));
                if (list(input,"pool").contains(key)) {
                    inPool=true;
                    hits.add(new SearchIndex.Hit(id,p,"r:"+rev,"FULLTEXT",0.5));
                }
                when(proof.read(eq(rev),eq(p),eq("MATH"),any(),any())).thenReturn(facts(sim,key,rev));
            }
            when(projections.read(q,null)).thenReturn(new KbCurrentPartProjection.Body(html.append("</div>").toString(),
                    null,keys,list(record,"assetIds"),null));
            when(questions.get(id)).thenReturn(q);
            if (sim.containsKey("sequence") && "B".equals(k)) { q.setStatus("DELETED"); }
            if (sim.containsKey("currentEligibility") && "B".equals(k)) {
                when(projections.read(q,null)).thenThrow(new QueryTimeoutException("test timeout"));
            } else {
                when(reviews.readiness(id)).thenReturn(new Readiness(""+id,"1","READY",true,false,"P",List.of(),
                        null,null,q.getContentHash(),null));
            }
            all.put(id,q);
            if (inPool) { items.add(q); }
        }
        when(questions.list(any())).thenAnswer(call->{
            com.ruoyi.knowledge.dto.KbQuestionQuery query=call.getArgument(0);
            if (!Integer.valueOf(33).equals(query.getPageSize()) && query.getIds()!=null && query.getIds().size()==1) {
                return List.of(all.get(query.getIds().get(0)));
            }
            return items;
        });
        boolean noText="NO_TEXT".equals(sim.getString("indexText"));
        boolean timed="TIMEOUT".equals(sim.getString("vector"));
        when(index.recall(anyString(),anyInt())).thenReturn(new SearchIndex.Recall(noText?List.of():hits,
                timed?List.of("VECTOR_TIMEOUT"):List.of(),false));
    }

    private List<String> keys(List<QuestionFinder.Row> rows) {
        return rows.stream().map(r->labels.get(r.questionId())+"/"+r.partKey()).toList();
    }

    @ParameterizedTest(name="{0}")
    @MethodSource("cases")
    void originalAndSimulated(String id) throws Exception {
        var test=DATA.getJSONArray("cases").toJavaList(JSONObject.class).stream()
                .filter(c->c.getString("id").equals(id)).findFirst().orElseThrow();
        var input=test.getJSONObject("input");
        prepare(input);
        var request=new LinkedHashMap<String,Object>();
        request.put("text",input.get("utterance"));
        request.put("limit",input.get("requested"));
        if (input.getJSONObject("context")!=null && input.getJSONObject("context").containsKey("anchor")) {
            request.put("anchor",Map.of("questionId","72135","rowVersion","1","contentRevisionId","269","partKey","P2"));
        }
        var reply=finder.find(request);
        var expected=test.getJSONObject("expected");
        var mapper=JsonMapper.builder().build();
        String wire=mapper.writeValueAsString(reply);
        assertFalse(wire.contains("steps_json") || wire.contains("answerHtml"));
        Files.createDirectories(Path.of("target"));
        Files.writeString(Path.of("target","contract-"+id+".json"),wire);
        assertEquals(list(expected,"exact"),keys(reply.results()),wire);
        assertEquals(expected.getIntValue("count"),reply.count());
        assertEquals(expected.getIntValue("gap"),reply.gap());
        assertEquals(new LinkedHashSet<>(list(expected,"near")),new LinkedHashSet<>(keys(reply.near())));
        if ("S09".equals(id)) {
            assertEquals(List.of("72151"),reply.pending().stream().map(QuestionFinder.Row::questionId).toList());
        } else { assertEquals(list(expected,"pending"),keys(reply.pending())); }
        if ("S08".equals(id)) { assertTrue(reply.gaps().stream().anyMatch(t->t.contains("超时"))); }
        for (var r:reply.results()) {
            var details=finder.detail(Map.of("questionId",r.questionId(),"rowVersion",r.rowVersion(),
                    "contentRevisionId",r.contentRevisionId(),"contentHash",r.readinessContentHash(),
                    "partKey",r.partKey(),"requiresPartKeys",r.requiresPartKeys()));
            if ("R04".equals(id)) { Files.writeString(Path.of("target","detail-R04.json"),mapper.writeValueAsString(details)); }
            assertEquals("72135".equals(r.questionId())?List.of("P1"):List.of(),r.requiresPartKeys());
        }
    }
    @Test void restrictionsRemainLocalAndUnknownConditionsAsk() {
        for (String text:List.of("用圆规比长短别用直尺","用圆规比长短，不得用直尺","用圆规比长短不要用直尺")) {
            var r=FindIntent.parse(FindRequest.parse(Map.of("text",text)),null);
            assertEquals(null,r.unresolved());
            assertEquals(List.of("must","must","exclude"),r.conditions().stream().map(FindIntent.Condition::mode).toList());
        }
        assertFalse(FindAliases.codeMatches("考点a-10","a-1"));
        assertTrue(FindAliases.codeMatches("考点a-1这节","a-1"));
        var decision=finder.find(Map.of("text","必须用圆规比长短且有图"));
        assertTrue(decision.results().isEmpty() && decision.clarification()!=null);
        var intent=FindIntent.parse(FindRequest.parse(Map.of("text","找一道光合作用的题",
                "filters",Map.of("difficultyLevels",List.of(2)))),null);
        assertTrue(intent.conditions().stream().anyMatch(c->"光合作用".equals(c.label())));
        var exclude=FindRequest.parse(Map.of("text","圆规排序题，不能有两种解法"));
        var plan=FindIntent.parse(exclude,null);
        var question=new PartMatch.Input("P1",1,"圆规","线段从短到长排序",2,"SOLVING",
                new FindEvidence.Facts(Set.of(),List.of(),false));
        assertEquals(PartMatch.Group.PENDING,new PartMatch(exclude,plan,null).check(question).group());
    }
    @Test void wholeIsNotEvidenceForEveryPart() {
        var entry=new FindPool.Entry(new KbQuestion(),Set.of(),
                List.of(new SearchIndex.Hit(1,"","r:1","VECTOR",1)));
        assertTrue(entry.channels("P1").isEmpty());
        assertEquals(List.of("VECTOR"),entry.channels(""));
        var request=FindRequest.parse(Map.of("text","用圆规比长短，不要只问圆规开口"));
        var plan=FindIntent.parse(request,null);
        assertEquals(null,plan.unresolved());
        assertFalse(plan.needsEvidence());
        assertEquals(List.of("must","must","exclude"),plan.conditions().stream().map(FindIntent.Condition::mode).toList());
    }

    @Test void directionTypeAndTopicCannotDisappear() {
        var facts=new FindEvidence.Facts(Set.of(),List.of(),false);
        var q=new PartMatch.Input("P1",1,"用圆规","把三条线段从短到长排序",2,"SOLVING",facts);
        for (String s:List.of("只要三条线段从长到短排","只要选择题的圆规排序","第1问判断方向变化，第2问三条线段排序")) {
            var request=FindRequest.parse(Map.of("text",s));
            var intent=FindIntent.parse(request,null);
            assertFalse(new PartMatch(request,intent,null).check(q).group()==PartMatch.Group.EXACT,s);
        }
        var plan=FindIntent.parse(FindRequest.parse(Map.of("text","找一道光合作用的填空题")),null);
        assertTrue(plan.conditions().stream().anyMatch(c->"光合作用".equals(c.label())));
        assertTrue(plan.conditions().stream().anyMatch(c->"FILL".equals(c.key())));
    }

    @Test void detailAndAnchorRespectNormalListing() {
        when(questions.list(any())).thenReturn(List.of());
        var ref=Map.<String,Object>of("questionId","91","rowVersion","1","contentHash","f".repeat(64));
        assertEquals(409,assertThrows(ServiceException.class,()->bodies.pinned(ref,true)).getCode());
        assertEquals(409,assertThrows(ServiceException.class,()->bodies.pinned(ref,false)).getCode());
    }

    @Test void pinUsesActualItemOrderAndWholeDetailsRemainValid() {
        var input=DATA.getJSONArray("cases").getJSONObject(0).getJSONObject("input");
        prepare(input);
        var anchor=Map.of("questionId","72135","rowVersion","1","contentRevisionId","269","partKey","P2");
        var wrong=finder.find(Map.of("text","照这道题的第一问比长短","anchor",anchor));
        assertTrue(wrong.results().isEmpty() && wrong.clarification().contains("问序"));
        assertEquals(2,FindIntent.requestedPart("照这道的第二问再找两道"));
        assertEquals(1,FindIntent.requestedPart("第 1 问比长短"));
        var request=new LinkedHashMap<String,Object>(anchor);
        request.remove("partKey");
        request.put("contentHash",RECORDS.getJSONObject("A").getString("contentHash"));
        when(proof.read(eq(269L),eq(""),eq("MATH"),any(),any())).thenReturn(new FindEvidence.Facts(Set.of(),List.of(),false));
        assertEquals(null,bodies.detail(request).partKey());
        var old=questions.get(72135L);
        old.setContentRevisionId(null);
        request.put("contentRevisionId",null);
        assertEquals(null,bodies.pinned(request,true).getContentRevisionId());
    }

    @Test void textTimeoutKeepsCurrentAuthorizedCandidates() {
        var input=DATA.getJSONArray("cases").getJSONObject(0).getJSONObject("input");
        prepare(input);
        org.mockito.Mockito.doThrow(new QueryTimeoutException("text")).when(questions).list(
                org.mockito.ArgumentMatchers.argThat(q->q!=null && q.getQuery()!=null));
        var reply=finder.find(Map.of("text","用圆规比长短","limit",2));
        assertEquals(2,reply.count());
        assertTrue(reply.candidateSearchLimited() && reply.gaps().stream().anyMatch(s->s.contains("查询超时")));
    }

    private KbQuestion visible(long id,String stem,Long revision,String type,long point) {
        var q=new KbQuestion();
        q.setId(id);
        q.setSubject("MATH");
        q.setQuestionType(type);
        q.setDifficultyLevel(3);
        q.setKpIds(List.of(point));
        q.setStatus("READY");
        q.setContentRevisionId(revision);
        q.setRowVersion(revision==null?1L:2L);
        q.setStemHtml(stem);
        q.setStemText(org.jsoup.Jsoup.parseBodyFragment(stem).text());
        all.put(id,q);
        q.setContentHash("e".repeat(64));
        when(questions.get(id)).thenReturn(q);
        when(reviews.readiness(id)).thenReturn(new Readiness(""+id,""+q.getRowVersion(),"READY",true,false,
                "P",List.of(),null,null,q.getContentHash(),null));
        List<String> keys=revision==null?List.of():List.of("P1","P2");
        when(projections.read(q,null)).thenReturn(new KbCurrentPartProjection.Body(stem,null,keys,List.of(),null));
        return q;
    }

    @Test void exactLegacyFragmentSurvivesIdOrderAndEarlyWindow() {
        String literal="能量出长度的线是";
        var exact=visible(2074,literal+"（　　）。",null,"FILL",98);
        var byId=new ArrayList<KbQuestion>();
        var hits=new ArrayList<SearchIndex.Hit>();
        for (long id=9000;id>8940;id--) {
            // Newer NORMAL rows from both index channels used to push the true original past SQL LIMIT.
            byId.add(visible(id,"各线段长几厘米",null,"FILL",98));
            hits.add(new SearchIndex.Hit(id,"","v:1",id>8970?"FULLTEXT":"VECTOR",0.1));
        }
        byId.add(exact);
        hits.add(new SearchIndex.Hit(2074,"","v:1","VECTOR",.99));
        when(index.recall(anyString(),anyInt())).thenReturn(new SearchIndex.Recall(hits,List.of(),false));
        when(questions.list(any())).thenAnswer(call->{
            com.ruoyi.knowledge.dto.KbQuestionQuery q=call.getArgument(0);
            assertEquals("NORMAL",q.getPurpose());
            assertEquals("FILL",q.getQuestionType());
            assertEquals(61,q.getIds().size());
            return byId.stream().limit(q.getPageSize()).toList();
        });
        when(proof.read(eq(null),eq(""),eq("MATH"),any(),any()))
                .thenReturn(new FindEvidence.Facts(Set.of(98L),List.of(),false));
        var input=Map.<String,Object>of("text",literal,"filters",Map.of("subject","MATH","status","READY",
                "questionType","FILL","knowledgePointIds",List.of("98")),"limit",1);
        var result=finder.find(input);
        assertEquals(1,result.count());
        assertEquals("2074",result.results().get(0).questionId());
        assertEquals(List.of("VECTOR"),result.results().get(0).channels());
        org.mockito.Mockito.verify(reviews).finderQuestions(List.of(2074L));
        org.mockito.Mockito.verify(reviews,org.mockito.Mockito.never()).readiness(2074L);
        org.mockito.Mockito.verify(questions,org.mockito.Mockito.never()).get(2074L);
        org.mockito.Mockito.doReturn(Map.of()).when(reviews).finderQuestions(any());
        assertEquals(0,finder.find(input).count());
        org.mockito.Mockito.doThrow(new QueryTimeoutException("batch")).when(reviews).finderQuestions(any());
        var timeout=finder.find(input);
        assertTrue(timeout.candidateSearchLimited() && timeout.results().isEmpty());
        org.mockito.Mockito.verify(reviews,org.mockito.Mockito.never()).readiness(2074L);
    }

    @Test void quoteInCurrentCommonStemLocatesGroupButWholePointIsNotPartEvidence() {
        String literal="一间社区工作室按下表分段缴纳电费";
        String group=literal+"。<div data-kb-role='group'><div data-item-key='P1'>求电量</div>"
                +"<div data-item-key='P2'>求电费</div></div>";
        var q=visible(73966,group,2947L,"SOLVING",32);
        when(questions.list(any())).thenReturn(List.of(q));
        when(index.recall(anyString(),anyInt())).thenReturn(new SearchIndex.Recall(List.of(
                new SearchIndex.Hit(73966,"","r:2947","FULLTEXT",.94)),List.of(),false));
        when(proof.read(eq(2947L),anyString(),eq("MATH"),any(),any()))
                .thenReturn(new FindEvidence.Facts(Set.of(),List.of(),false));
        var input=Map.<String,Object>of("text",literal,"filters",Map.of("subject","MATH","status","READY",
                "questionType","SOLVING","difficultyLevels",List.of(3),"knowledgePointIds",List.of("32")),"limit",1);
        var first=finder.find(input);
        assertEquals(0,first.count());
        assertEquals(1,first.gap());
        assertEquals(List.of("P1","P2"),first.pending().stream().map(QuestionFinder.Row::partKey).toList());
        assertTrue(first.pending().stream().noneMatch(QuestionFinder.Row::usable));
        when(proof.read(eq(2947L),eq("P2"),eq("MATH"),any(),any()))
                .thenReturn(new FindEvidence.Facts(Set.of(32L),List.of(),false));
        var second=finder.find(input);
        assertEquals(1,second.count());
        assertEquals(List.of("P2"),second.results().stream().map(QuestionFinder.Row::partKey).toList());
        assertEquals("P1",second.pending().get(0).partKey());
    }

    @Test void gradeAndAllOralTermsRemainRequiredOnOneQuestion() {
        var cases=List.of(
                List.of("小学一年级 时针分针 认识整时 半时 画钟面","3267","时针、分针，整时和半时，请画钟面。","时针、分针，整时和半时。"),
                List.of("小学一年级 物体组合称重中的等量代换 两次替换","3279","物体组合称重，等量代换，请两次替换。","物体组合称重，等量代换。"),
                List.of("小学一年级 找规律 数列 图形 循环 分组","3271","循环分组的图形和数列，找规律。","循环分组的图形，找规律。"));
        when(index.recall(anyString(),anyInt())).thenReturn(new SearchIndex.Recall(List.of(),List.of(),false));
        when(questions.list(any())).thenAnswer(call->{
            com.ruoyi.knowledge.dto.KbQuestionQuery q=call.getArgument(0);
            assertEquals("G1",q.getGrade());
            return List.of();
        });
        for (var sample:cases) {
            var points="3271".equals(sample.get(1))?List.of("3271","3272"):List.of(sample.get(1));
            var request=FindRequest.parse(Map.of("text",sample.get(0),"limit",10,"filters",
                    Map.of("subject","MATH","status","READY","knowledgePointIds",points)));
            var plan=FindIntent.parse(request,null);
            assertEquals("G1",plan.grade());
            assertEquals(null,plan.literal());
            assertTrue(plan.conditions().stream().filter(c->c.key().startsWith("TERM_")).count()>=2);
            var judge=new PartMatch(request,plan,null);
            var facts=new FindEvidence.Facts(Set.copyOf(request.points()),List.of(),false);
            assertEquals(PartMatch.Group.EXACT,judge.check(new PartMatch.Input("P1",1,"",sample.get(2),1,"FILL",facts)).group());
            assertEquals(PartMatch.Group.NEAR,judge.check(new PartMatch.Input("P2",2,"",sample.get(3),1,"FILL",facts)).group());
            if (points.size()==2) {
                var one=new FindEvidence.Facts(Set.of(3271L),List.of(),false);
                var part=new PartMatch.Input("P1",1,"",sample.get(2),1,"FILL",one);
                assertEquals(PartMatch.Group.NEAR,judge.check(part).group());
            }
            assertEquals(10,finder.find(Map.of("text",sample.get(0),"limit",10,
                    "filters",request.filters())).gap());
        }
    }

    @Test void stopAfterFirstQualifiedQuestionAndKeepPreferences() {
        var first=visible(31,"光合作用",null,"FILL",1);
        var second=visible(32,"光合作用",null,"FILL",1);
        second.setDifficultyLevel(2);
        when(questions.list(any())).thenReturn(List.of(first,second));
        when(index.recall(anyString(),anyInt())).thenReturn(new SearchIndex.Recall(List.of(),List.of(),false));
        assertEquals("31",finder.find(Map.of("text","光合作用")).results().get(0).questionId());
        org.mockito.Mockito.verify(reviews,org.mockito.Mockito.never()).readiness(32L);
        org.mockito.Mockito.verify(projections,org.mockito.Mockito.never()).read(second,null);
        assertEquals("32",finder.find(Map.of("text","光合作用，最好二档")).results().get(0).questionId());
    }

    @Test void invalidInputsNeverBroaden() {
        assertThrows(ServiceException.class,()->finder.find(Map.of("text","找题","filters",Map.of("grade",1))));
        assertThrows(ServiceException.class,()->finder.find(Map.of("text","找题","limit",31)));
        assertThrows(ServiceException.class,()->finder.find(Map.of("text","找题","anchor",
                Map.of("questionId","8","rowVersion","1","partKey","P2"))));
    }
}
