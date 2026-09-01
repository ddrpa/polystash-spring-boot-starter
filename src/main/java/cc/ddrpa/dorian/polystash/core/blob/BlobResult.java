package cc.ddrpa.dorian.polystash.core.blob;

import cc.ddrpa.dorian.polystash.core.exception.GeneralPolyStashException;
import cc.ddrpa.dorian.polystash.core.exception.IOErrorOccursException;

import java.io.IOException;

/**
 * Blob 操作结果包装类，用于处理 Blob 操作的成功和异常情况。
 * <p>
 * 当 Blob 操作成功时，返回 Blob 对象；当操作失败时，包装相应的异常信息。
 * <p>
 * 通过 get() 方法可以获取 Blob 对象或抛出相应的异常，实现了统一的
 * 结果处理接口，简化了调用方的异常处理逻辑。
 */
public class BlobResult {

    private final Blob blob;
    private final Throwable t;

    /**
     * 构造函数，创建包含成功结果的 BlobResult 实例。
     * <p>
     * 当 Blob 操作成功完成时使用此构造函数，结果中包含有效的 Blob 对象。
     *
     * @param blob 操作成功返回的 Blob 对象
     */
    public BlobResult(Blob blob) {
        this.blob = blob;
        this.t = null;
    }

    /**
     * 构造函数，创建包含异常结果的 BlobResult 实例。
     * <p>
     * 当 Blob 操作失败时使用此构造函数，结果中包含异常信息。
     *
     * @param ex 操作过程中发生的异常
     */
    public BlobResult(Exception ex) {
        this.blob = null;
        this.t = ex;
    }

    /**
     * 获取 Blob 对象或抛出相应的异常。
     * <p>
     * 如果操作成功，返回 Blob 对象；如果操作失败，根据异常类型
     * 抛出相应的异常。该方法处理了所有可能的异常类型，确保
     * 调用方能够获得明确的错误信息。
     * <p>
     * 支持的异常类型包括：
     * <ul>
     *   <li>PolyStash 相关异常（{@link GeneralPolyStashException} 及其子类）</li>
     *   <li>IO 异常（{@link IOException}）</li>
     *   <li>参数异常（{@link IllegalArgumentException}）</li>
     *   <li>其他运行时异常</li>
     * </ul>
     *
     * @return 操作成功时的 Blob 对象
     * @throws GeneralPolyStashException 当操作失败且异常可归类为 PolyStash 异常时
     * @throws IllegalArgumentException  当参数无效时
     * @throws IOException               当 IO 操作失败时
     * @throws RuntimeException          当遇到未处理的异常类型时
     */
    public Blob get() throws GeneralPolyStashException, IOException {
        if (t == null) {
            return blob;
        }

        if (t instanceof GeneralPolyStashException gpe) {
            throw gpe;
        } else if (t instanceof IOException ioe) {
            throw ioe;
        } else if (t instanceof IllegalArgumentException iae) {
            throw iae;
        } else if (t instanceof RuntimeException re) {
            throw re;
        } else {
            throw new IOErrorOccursException(
                    String.format("Unhandled exception type '%s' in BlobResult. This indicates a missing exception handler for: %s",
                            t.getClass().getSimpleName(), t.getMessage()), t);
        }
    }
}
