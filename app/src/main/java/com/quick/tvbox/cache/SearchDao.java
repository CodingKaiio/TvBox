package com.quick.tvbox.cache;

import androidx.room.Dao;
import androidx.room.Delete;
import androidx.room.Insert;
import androidx.room.Query;

import java.util.List;
import kotlinx.coroutines.flow.Flow;

@Dao
public interface SearchDao {

    @Insert
    void insert(SearchHistory trackData);

    @Delete
    void delete(SearchHistory trackData);

    @Query("DELETE FROM T_SEARCH")
    void deleteAll();

    @Query("SELECT * FROM T_SEARCH")
    List<SearchHistory> getAll();

    @Query("SELECT * FROM T_SEARCH ORDER BY id DESC")
    Flow<List<SearchHistory>> observeAll();

    @Query("SELECT * FROM T_SEARCH WHERE searchKeyWords=:keyword")
    List<SearchHistory> getByKeywords(String keyword);

}
