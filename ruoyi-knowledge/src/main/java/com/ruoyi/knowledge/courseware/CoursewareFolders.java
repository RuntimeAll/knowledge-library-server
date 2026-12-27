package com.ruoyi.knowledge.courseware;

import static com.ruoyi.knowledge.courseware.Courseware.*;
import java.util.*;

final class CoursewareFolders {
    private final Map<String,Folder> map = new LinkedHashMap<>();
    CoursewareFolders(List<Folder> source) { source.forEach(f->map.put(f.id(),f)); }
    Folder require(String id) {
        var f=map.get(id);
        check(f!=null,"课件目录不存在",404);
        return f;
    }
    String path(String id) {
        var stack=new ArrayDeque<String>();
        while (id!=null) {
            var f=require(id);
            stack.addFirst(f.name());
            check(stack.size()<=map.size(),"目录发生循环",409);
            id=f.parentId();
        }
        return stack.isEmpty()?"":String.join("/",stack)+"/";
    }
    Set<String> subtree(String id) {
        if (id==null) { return null; }
        require(id);
        Set<String> keys=new HashSet<>();
        keys.add(id);
        boolean added;
        do {
            added=false;
            for (var f:map.values()) {
                if (keys.contains(f.parentId()) && keys.add(f.id())) { added=true; }
            }
        } while (added);
        return keys;
    }
    void restrictTo(List<String> visible) {
        Set<String> active=new HashSet<>();
        for (String id:visible) {
            while (id!=null && active.add(id)) { id=require(id).parentId(); }
        }
        map.keySet().retainAll(active);
    }
    List<Folder> all() { return List.copyOf(map.values()); }
    String checkParent(String id) {
        return optional(id)==null?null:require(Courseware.id(id)).id();
    }
    Folder change(FolderCommand cmd,CoursewareRepository repo) {
        String name=label(cmd.name(),120);
        var prior=optional(cmd.id())==null ? null : require(id(cmd.id()));
        String parent=cmd.parentId()==null && prior!=null ? prior.parentId() : checkParent(cmd.parentId());
        if (parent!=null && prior!=null) {
            check(!subtree(prior.id()).contains(parent),"不能移入自身或下级目录",409);
        }
        String outline=cmd.outlineNodeId()==null && prior!=null ? prior.outlineNodeId() : optional(cmd.outlineNodeId());
        if (outline!=null) {
            check(outline.matches("[1-9][0-9]{0,18}") && new java.math.BigInteger(outline).bitLength()<=63,"大纲编号无效",400);
        }
        int order=cmd.sortOrder()!=null?cmd.sortOrder():(prior==null?0:prior.sortOrder());
        for (var sibling:map.values()) {
            if (sibling==prior || !Objects.equals(parent,sibling.parentId()) || !name.equalsIgnoreCase(sibling.name())) { continue; }
            check(prior==null && (outline==null || outline.equals(sibling.outlineNodeId())),"同级目录已存在",409);
            return sibling;
        }
        var f=new Folder(prior==null?UUID.randomUUID().toString():prior.id(),parent,name,order,outline);
        repo.folder(f,prior==null);
        return f;
    }
}
