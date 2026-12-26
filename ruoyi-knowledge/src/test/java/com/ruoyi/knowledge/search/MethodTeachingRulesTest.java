package com.ruoyi.knowledge.search;

import com.ruoyi.knowledge.search.MethodTeachingRules.Catalog;
import com.ruoyi.knowledge.search.MethodTeachingRules.Place;
import com.ruoyi.knowledge.search.MethodTeachingRules.Term;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MethodTeachingRulesTest {
    @Test
    void explicitTeachingOnly() {
        Catalog c=new Catalog();
        c.add(new Place(1,2,3,4,"MATH","1.2 数轴",5L,1L,"工程问题"));
        c.add(new Place(1,2,5,4,"MATH","角的再认识（平角、周角与角的分类）",null,null,null));
        assertTrue(c.match(new Term(4,1,"MATH","MATH_WORK_RATE","工作量与效率换算法")).isEmpty());
        assertTrue(c.match(new Term(6,1,"MATH","MATH_FULL_TURN","周角等分法")).isEmpty());
        assertTrue(c.match(new Term(9,1,"MATH","MATH_CASES","分类讨论法")).isEmpty());
    }
    @Test
    void severalBooksDoNotDuplicateMethodsOrLinkOtherSubjects() {
        Catalog c=new Catalog();
        c.add(new Place(1,2,3,4,"MATH","3.1 平均数",5L,1L,"平均数"));
        c.add(new Place(1,2,3,4,"MATH","3.1 平均数",null,null,null));
        c.add(new Place(10,1,15,1,"MATH","1 平均数与方差",null,null,null));
        var result=c.match(new Term(21,1,"MATH","MATH_MEAN","求算术平均数"));
        assertEquals(2,result.size());
        assertNull(result.get(0).place().kp());
        assertTrue(c.match(new Term(21,2,"MATH","MATH_MEAN","求算术平均数")).isEmpty());
        assertTrue(c.match(new Term(22,1,"SCIENCE","SCIENCE_MEAN","平均数")).isEmpty());
    }
    @Test
    void futureVerifiedMethodsMatchFullTextWithoutConfiguration() {
        Catalog c=new Catalog();
        c.add(new Place(1,2,3,4,"SCIENCE","1.2 控制变量",null,null,null));
        assertEquals(1,c.match(new Term(55,1,"SCIENCE","SCI_VARIABLE","控制变量法")).size());
        assertTrue(c.match(new Term(56,1,"SCIENCE","SCI_OTHER","变量法")).isEmpty());
    }
}
