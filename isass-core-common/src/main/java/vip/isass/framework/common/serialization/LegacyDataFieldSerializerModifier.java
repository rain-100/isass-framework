// SPDX-License-Identifier: LGPL-3.0-only
package vip.isass.framework.common.serialization;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.BeanDescription;
import com.fasterxml.jackson.databind.SerializationConfig;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.fasterxml.jackson.databind.ser.BeanPropertyWriter;
import com.fasterxml.jackson.databind.ser.BeanSerializerModifier;
import java.util.ArrayList;
import java.util.List;

/**
 * 第三方 Jackson 2 调用链也必须遵守记录的字段可见性。
 */
public final class LegacyDataFieldSerializerModifier extends BeanSerializerModifier {
    @Override
    public List<BeanPropertyWriter> changeProperties(SerializationConfig config, BeanDescription bean,
                                                    List<BeanPropertyWriter> properties) {
        List<BeanPropertyWriter> protectedProperties = new ArrayList<>(properties.size());
        properties.forEach(property -> protectedProperties.add(new ProtectedWriter(property)));
        return protectedProperties;
    }

    private static final class ProtectedWriter extends BeanPropertyWriter {
        private ProtectedWriter(BeanPropertyWriter source) {
            super(source);
        }

        @Override
        public void serializeAsField(Object bean, JsonGenerator generator, SerializerProvider provider)
                throws Exception {
            if (!HiddenDataFields.contains(bean, getName())) {
                super.serializeAsField(bean, generator, provider);
            }
        }
    }
}
