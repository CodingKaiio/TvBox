package com.quick.tvbox.util;
public class HistoryHelper {
    
    private static Integer[] hisNumArray = {20, 40, 60, 80, 100};

    public static String getHomeRecName(int index) {
        switch (index) {
            case 0: return "豆瓣热播";
            case 2: return "最近观看";
            default: return "站点推荐";
        }
    }

    public static final int getHisNum(int index){
        Integer value = null;
        if(index>=0 && index < hisNumArray.length){
            value = hisNumArray[index];
        }else{
            value = hisNumArray[0];
        }
        return value;
    }
}
