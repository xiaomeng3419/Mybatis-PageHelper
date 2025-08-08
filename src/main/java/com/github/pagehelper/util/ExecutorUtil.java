/*
 * The MIT License (MIT)
 *
 * Copyright (c) 2014-2022 abel533@gmail.com
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in
 * all copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
 * THE SOFTWARE.
 */

package com.github.pagehelper.util;

import com.github.pagehelper.BoundSqlInterceptor;
import com.github.pagehelper.Dialect;
import com.github.pagehelper.PageException;
import org.apache.ibatis.builder.annotation.ProviderSqlSource;
import org.apache.ibatis.cache.CacheKey;
import org.apache.ibatis.executor.Executor;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.mapping.ParameterMapping;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.ResultHandler;
import org.apache.ibatis.session.RowBounds;

import java.lang.reflect.Field;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * @author liuzenghui
 */
public abstract class ExecutorUtil {

    private static Field additionalParametersField;

    private static Field providerMethodArgumentNamesField;

    static {
        try {
            additionalParametersField = BoundSql.class.getDeclaredField("additionalParameters");
            additionalParametersField.setAccessible(true);
        } catch (NoSuchFieldException e) {
            throw new PageException("获取 BoundSql 属性 additionalParameters 失败: " + e, e);
        }
        try {
            //兼容低版本
            providerMethodArgumentNamesField = ProviderSqlSource.class.getDeclaredField("providerMethodArgumentNames");
            providerMethodArgumentNamesField.setAccessible(true);
        } catch (NoSuchFieldException ignore) {
        }
    }

    /**
     * 获取 BoundSql 属性值 additionalParameters
     *
     * @param boundSql
     * @return
     */
    public static Map<String, Object> getAdditionalParameter(BoundSql boundSql) {
        try {
            return (Map<String, Object>) additionalParametersField.get(boundSql);
        } catch (IllegalAccessException e) {
            throw new PageException("获取 BoundSql 属性值 additionalParameters 失败: " + e, e);
        }
    }

    /**
     * 获取 ProviderSqlSource 属性值 providerMethodArgumentNames
     *
     * @param providerSqlSource
     * @return
     */
    public static String[] getProviderMethodArgumentNames(ProviderSqlSource providerSqlSource) {
        try {
            return providerMethodArgumentNamesField != null ? (String[]) providerMethodArgumentNamesField.get(providerSqlSource) : null;
        } catch (IllegalAccessException e) {
            throw new PageException("获取 ProviderSqlSource 属性值 providerMethodArgumentNames: " + e, e);
        }
    }

    /**
     * 尝试获取已经存在的在 MS，提供对手写count和page的支持
     *
     * @param configuration
     * @param msId
     * @return
     */
    public static MappedStatement getExistedMappedStatement(Configuration configuration, String msId) {
        MappedStatement mappedStatement = null;
        try {
            mappedStatement = configuration.getMappedStatement(msId, false);
        } catch (Throwable t) {
            //ignore
        }
        return mappedStatement;
    }

    /**
     * 执行手动设置的 count 查询，该查询支持的参数必须和被分页的方法相同
     *
     * @param executor
     * @param countMs
     * @param parameter
     * @param boundSql
     * @param resultHandler
     * @return
     * @throws SQLException
     */
    public static Long executeManualCount(Executor executor, MappedStatement countMs,
                                          Object parameter, BoundSql boundSql,
                                          ResultHandler resultHandler) throws SQLException {
        CacheKey countKey = executor.createCacheKey(countMs, parameter, RowBounds.DEFAULT, boundSql);
        BoundSql countBoundSql = countMs.getBoundSql(parameter);
        Object countResultList = executor.query(countMs, parameter, RowBounds.DEFAULT, resultHandler, countKey, countBoundSql);
        //某些数据（如 TDEngine）查询 count 无结果时返回 null
        if (countResultList == null || ((List) countResultList).isEmpty()) {
            return 0L;
        }
        return ((Number) ((List) countResultList).get(0)).longValue();
    }

    /**
     * 执行自动生成的 count 查询
     *
     * @param dialect
     * @param executor
     * @param countMs
     * @param parameter
     * @param boundSql
     * @param rowBounds
     * @param resultHandler
     * @return
     * @throws SQLException
     */
    public static Long executeAutoCount(Dialect dialect, Executor executor, MappedStatement countMs,
                                        Object parameter, BoundSql boundSql,
                                        RowBounds rowBounds, ResultHandler resultHandler) throws SQLException {
        Map<String, Object> additionalParameters = getAdditionalParameter(boundSql);
        //创建 count 查询的缓存 key
        CacheKey countKey = executor.createCacheKey(countMs, parameter, RowBounds.DEFAULT, boundSql);
        //调用方言获取 count sql
        String countSql = dialect.getCountSql(countMs, boundSql, parameter, rowBounds, countKey);
        System.out.println("========coutnsql:"+countSql);
        //countKey.update(countSql);
        BoundSql countBoundSql = new BoundSql(countMs.getConfiguration(), countSql, boundSql.getParameterMappings(), parameter);
        //当使用动态 SQL 时，可能会产生临时的参数，这些参数需要手动设置到新的 BoundSql 中
        for (String key : additionalParameters.keySet()) {
            countBoundSql.setAdditionalParameter(key, additionalParameters.get(key));
        }
        //对 boundSql 的拦截处理
        if (dialect instanceof BoundSqlInterceptor.Chain) {
            countBoundSql = ((BoundSqlInterceptor.Chain) dialect).doBoundSql(BoundSqlInterceptor.Type.COUNT_SQL, countBoundSql, countKey);
        }
        //执行 count 查询
        Object countResultList = executor.query(countMs, parameter, RowBounds.DEFAULT, resultHandler, countKey, countBoundSql);
        //某些数据（如 TDEngine）查询 count 无结果时返回 null
        if (countResultList == null || ((List) countResultList).isEmpty()) {
            return 0L;
        }
        return ((Number) ((List) countResultList).get(0)).longValue();
    }

    /**
     * 分页查询
     *
     * @param dialect
     * @param executor
     * @param ms
     * @param parameter
     * @param rowBounds
     * @param resultHandler
     * @param boundSql
     * @param cacheKey
     * @param <E>
     * @return
     * @throws SQLException
     */
    public static <E> List<E> pageQuery(Dialect dialect, Executor executor, MappedStatement ms, Object parameter,
                                        RowBounds rowBounds, ResultHandler resultHandler,
                                        BoundSql boundSql, CacheKey cacheKey) throws SQLException {
        //判断是否需要进行分页查询
        if (dialect.beforePage(ms, parameter, rowBounds)) {
            //生成分页的缓存 key
            CacheKey pageKey = cacheKey;
            //处理参数对象
            parameter = dialect.processParameterObject(ms, parameter, boundSql, pageKey);
            //调用方言获取分页 sql
            String pageSql = dialect.getPageSql(ms, boundSql, parameter, rowBounds, pageKey);
            System.out.println("====PageBoundSql："+ pageSql);
//            System.out.println("====PageBoundSql, par："+ JSONUtils.toJSONString(parameter));
            if (pageSql.contains("LIMIT") || pageSql.contains("limit")) {
//                pageSql = replaceLimitPlaceholders(pageSql, (Map<String, Object>) parameter);
                System.out.println("=============new SQL:" + pageSql);
            }else {
                System.out.println("=============");
            }


            Map<String, Object> additionalParameters = getAdditionalParameter(boundSql);
            List<ParameterMapping> parameterMappings = boundSql.getParameterMappings();
            List<ParameterMapping> newMapping = new ArrayList<ParameterMapping>();
            if(!parameterMappings.isEmpty()){
                for (ParameterMapping it : parameterMappings) {
                    if(it.getProperty().equals("First_PageHelper") || it.getProperty().equals("Second_PageHelper")){
                        continue;
                    }
                    newMapping.add(it);
                }
            }
//            BoundSql pageBoundSql = new BoundSql(ms.getConfiguration(), pageSql, newMapping, parameter);
            BoundSql pageBoundSql = new BoundSql(ms.getConfiguration(), pageSql, boundSql.getParameterMappings(), parameter);

            //设置动态参数
            for (String key : additionalParameters.keySet()) {
                pageBoundSql.setAdditionalParameter(key, additionalParameters.get(key));
            }
            //对 boundSql 的拦截处理
            if (dialect instanceof BoundSqlInterceptor.Chain) {
                pageBoundSql = ((BoundSqlInterceptor.Chain) dialect).doBoundSql(BoundSqlInterceptor.Type.PAGE_SQL, pageBoundSql, pageKey);
            }
            //执行分页查询
//            return executor.query(ms, parameter, RowBounds.DEFAULT, resultHandler, pageKey, pageBoundSql);
            return executor.query(ms, excludeParam((Map<String, Object>) parameter), RowBounds.DEFAULT, resultHandler, pageKey, pageBoundSql);
        } else {
            //不执行分页的情况下，也不执行内存分页
            System.out.println("=========");
            return executor.query(ms, parameter, RowBounds.DEFAULT, resultHandler, cacheKey, boundSql);
        }
    }

    private static Map<String , Object> excludeParam(Map<String, Object> paramMap){
        paramMap.remove("First_PageHelper");
        paramMap.remove("Second_PageHelper");
        return paramMap;
    }


    public static String replaceLimitPlaceholders(String sql, Map<String, Object> paramMap) {
        // 正则匹配LIMIT子句（不区分大小写）
        Pattern pattern = Pattern.compile(
                "\\bLIMIT\\b\\s*(.*?)(?=\\s*(?:;|\\b(?:ORDER\\s+BY|GROUP\\s+BY|HAVING|WINDOW|UNION|EXCEPT|INTERSECT|FOR|LOCK|INTO\\s+OUTFILE|PROCEDURE|INTO|OUTFILE)\\b|$))",
                Pattern.CASE_INSENSITIVE
        );
        Matcher matcher = pattern.matcher(sql);

        if (matcher.find()) {
            String entireLimitClause = matcher.group(0); // 完整LIMIT子句
            int placeholderCount = countPlaceholders(entireLimitClause);

            if (placeholderCount == 0) {
                return sql; // 无占位符直接返回
            }

            // 验证参数是否存在
            if (!paramMap.containsKey("First_PageHelper")) {
                throw new IllegalArgumentException("Missing 'first' parameter for LIMIT clause");
            }
            Object firstValue = paramMap.get("First_PageHelper");

            Object secondValue = null;
            if (paramMap.containsKey("Second_PageHelper")) {
                if (!paramMap.containsKey("Second_PageHelper")) {
                    throw new IllegalArgumentException("Missing 'second' parameter for two placeholders");
                }
                secondValue = paramMap.get("Second_PageHelper");
            }

            // 替换占位符并处理逗号
            String newLimitClause = replacePlaceholders(
                    entireLimitClause,
                    secondValue,
                    firstValue,
                    placeholderCount
            );

            // 拼接新SQL
            return sql.substring(0, matcher.start())
                    + newLimitClause
                    + sql.substring(matcher.end());
        }
        return sql; // 未找到LIMIT子句
    }

    private static int countPlaceholders(String clause) {
        int count = 0;
        for (char c : clause.toCharArray()) {
            if (c == '?') count++;
        }
        return count;
    }

    private static String replacePlaceholders(
            String clause,
            Object firstValue,
            Object secondValue,
            int totalPlaceholders
    ) {
        StringBuilder result = new StringBuilder();
        int currentCount = 0; // 当前遇到的占位符计数
        boolean afterFirstPlaceholder = false; // 标记是否已处理第一个占位符
        System.out.println("secondValue");
        System.out.println(secondValue);
        for (char c : clause.toCharArray()) {
            if (c == '?') {
                currentCount++;
                if (currentCount == 1) {
                    result.append(firstValue).append(" ");
//                    result.append("? ");
                    afterFirstPlaceholder = true;
                } else if (currentCount == 2) {
                    // 添加OFFSET关键字并替换第二个占位符
//                    result.append(" OFFSET ").append(secondValue);
//                    result.append(" OFFSET ").append("?");
                    result.append(" ").append(secondValue);
                } else {
                    result.append('?'); // 多余占位符保留
                }
            } else {
                result.append(c);
            }
        }
        return result.toString();
    }

}
